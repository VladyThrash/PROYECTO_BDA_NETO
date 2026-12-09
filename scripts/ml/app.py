# Microservio de inferencia ML (FastAPI)
# Puede ser consumido internamente por el backend de Spring Boot (http://ml_service:8000)
# cada vez que un productor publica un lote nuevo. Calcula la banda de precios
# (p25, p50, p75) para registrarla en "estimacion_mercado" antes de que lleguen
# los cierres de venta.

import os
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

import joblib
import pandas as pd
import psycopg
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from train import entrenar_y_guardar, obtener_conexion

MODEL_PATH = Path(os.getenv("MODEL_PATH", "/app/artifacts/modelo_precios.joblib"))

# Diccionario en memoria para mantener el modelo cargado y responder en milisegundos
estado_modelo: dict = {"artefacto": None}


def cargar_artefacto_en_memoria() -> bool:
    # Carga el archivo .joblib desde el volumen compartido si ya fue entrenado.
    if MODEL_PATH.exists():
        estado_modelo["artefacto"] = joblib.load(MODEL_PATH)
        return True
    estado_modelo["artefacto"] = None
    return False


@asynccontextmanager
async def lifespan(_: FastAPI):
    # Al arrancar el contenedor intenta cargar el modelo; si aún no existe,
    # no tumba el servicio para permitir invocar POST /reentrenar
    cargar_artefacto_en_memoria()
    yield


app = FastAPI(
    title="NETO - Servicio de Estimación de Precios (ML)",
    version="1.0.0",
    lifespan=lifespan,
)


# Esquemas de entrada / salida (Contrato REST)
class SolicitudPrediccion(BaseModel):
    id_producto: int = Field(..., gt=0, description="ID del catálogo producto")
    id_region: int = Field(..., gt=0, description="ID de la región pesquera/agrícola")
    cantidad_lote: float = Field(..., gt=0, description="Volumen inicial publicado del lote")
    edad_producto_horas: float = Field(default=0.0, ge=0, description="Horas desde cosecha/captura")
    fecha_referencia: Optional[datetime] = None
    # Campos climáticos opcionales: si vienen vacíos, se buscan en PostgreSQL
    temperatura_celsius: Optional[float] = None
    precipitacion_mm: Optional[float] = None
    velocidad_viento: Optional[float] = None
    alerta_meteorologica: Optional[bool] = None


class BandaPrecio(BaseModel):
    # Estructura idéntica al tipo compuesto "precio_estimado_type" de PostgreSQL
    p25: float
    p50: float
    p75: float


class RespuestaPrediccion(BaseModel):
    id_producto: int
    id_region: int
    precio_estimado: BandaPrecio
    fuente_clima: str
    version_modelo: str


def resolver_clima(req: SolicitudPrediccion) -> tuple[dict, str]:
    # Obtiene variables meteorológicas desde el request o consulta el último clima en Postgres.
    campos_provistos = [
        req.temperatura_celsius,
        req.precipitacion_mm,
        req.velocidad_viento,
        req.alerta_meteorologica,
    ]
    # Caso A: El cliente ya mandó todas las variables climáticas
    if all(v is not None for v in campos_provistos):
        return (
            {
                "temperatura_celsius": float(req.temperatura_celsius),
                "precipitacion_mm": float(req.precipitacion_mm),
                "velocidad_viento": float(req.velocidad_viento),
                "alerta_meteorologica": int(bool(req.alerta_meteorologica)),
            },
            "payload_cliente",
        )

    # Caso B: Buscamos el registro meteorológico más reciente de esa región en PostgreSQL
    query = """
        SELECT temperatura_celsius, precipitacion_mm, velocidad_viento, alerta_meteorologica
        FROM contexto_climatico
        WHERE id_region = %s
        ORDER BY fecha_hora_registro DESC
        LIMIT 1
    """
    try:
        with obtener_conexion() as conn:
            with conn.cursor() as cur:
                cur.execute(query, (req.id_region,))
                fila = cur.fetchone()
    except psycopg.Error:
        fila = None

    if fila:
        temp, precip, viento, alerta = fila
        return (
            {
                "temperatura_celsius": float(req.temperatura_celsius) if req.temperatura_celsius is not None else (float(temp) if temp is not None else None),
                "precipitacion_mm": float(req.precipitacion_mm) if req.precipitacion_mm is not None else (float(precip) if precip is not None else None),
                "velocidad_viento": float(req.velocidad_viento) if req.velocidad_viento is not None else (float(viento) if viento is not None else None),
                "alerta_meteorologica": int(bool(req.alerta_meteorologica)) if req.alerta_meteorologica is not None else int(bool(alerta)),
            },
            "postgres_contexto_climatico",
        )

    # Caso C: Sin registros climáticos en BD; SimpleImputer usará las medianas del entrenamiento
    return (
        {
            "temperatura_celsius": req.temperatura_celsius,
            "precipitacion_mm": req.precipitacion_mm,
            "velocidad_viento": req.velocidad_viento,
            "alerta_meteorologica": int(bool(req.alerta_meteorologica)) if req.alerta_meteorologica is not None else 0,
        },
        "imputacion_mediana_entrenamiento",
    )


# ENDPOINTS REST
@app.get("/health")
def health():
    # Endpoint de monitoreo usado por Docker healthcheck y Spring Boot.
    artefacto = estado_modelo["artefacto"]
    return {
        "status": "ok",
        "modelo_cargado": artefacto is not None,
        "version": artefacto["version"] if artefacto else None,
        "entrenado_en": artefacto["entrenado_en"] if artefacto else None,
        "registros_entrenamiento": artefacto["registros_entrenamiento"] if artefacto else 0,
        "metricas_validacion": artefacto["metricas_validacion"] if artefacto else None,
    }


@app.post("/predecir", response_model=RespuestaPrediccion)
def predecir(req: SolicitudPrediccion):
    # Calcula la banda estimada (p25, p50, p75) para un lote recién publicado.
    artefacto = estado_modelo["artefacto"]
    if artefacto is None:
        raise HTTPException(
            status_code=503,
            detail="El modelo aún no ha sido entrenado. Ejecuta POST /reentrenar primero.",
        )

    clima, fuente_clima = resolver_clima(req)
    fecha_ref = req.fecha_referencia or datetime.now(timezone.utc)

    # Armamos el DataFrame con los mismos nombres de columna usados en train.py
    fila_entrada = pd.DataFrame(
        [
            {
                "id_producto": req.id_producto,
                "id_region": req.id_region,
                "cantidad_vendida": req.cantidad_lote,
                "edad_producto_horas": req.edad_producto_horas,
                "temperatura_celsius": clima["temperatura_celsius"],
                "precipitacion_mm": clima["precipitacion_mm"],
                "velocidad_viento": clima["velocidad_viento"],
                "alerta_meteorologica": clima["alerta_meteorologica"],
                "mes": fecha_ref.month,
                "dia_semana": fecha_ref.weekday(),
            }
        ]
    )

    X_t = artefacto["preprocesador"].transform(fila_entrada)
    modelos = artefacto["modelos"]

    # No se pueden estimar precios negativos ni en cero
    raw_q = [
        max(0.01, float(modelos["p25"].predict(X_t)[0])),
        max(0.01, float(modelos["p50"].predict(X_t)[0])),
        max(0.01, float(modelos["p75"].predict(X_t)[0])),
    ]

    # Ordenamos los cuantiles para evitar "quantile crossing" y garantizar p25 <= p50 <= p75
    p25, p50, p75 = sorted(round(v, 2) for v in raw_q)

    return RespuestaPrediccion(
        id_producto=req.id_producto,
        id_region=req.id_region,
        precio_estimado=BandaPrecio(p25=p25, p50=p50, p75=p75),
        fuente_clima=fuente_clima,
        version_modelo=artefacto["version"],
    )


@app.post("/reentrenar")
def reentrenar():
    # Reentrena el modelo contra vw_dataset_ml y lo recarga en caliente sin reiniciar.
    try:
        resumen = entrenar_y_guardar(str(MODEL_PATH))
        cargar_artefacto_en_memoria()
        return {"status": "reentrenado", **resumen}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc