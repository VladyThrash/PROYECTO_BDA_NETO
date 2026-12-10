# Servicio de inferencia cuantílica y planificador semanal (Capa ML de Neto)
# Expone los endpoints REST (/health y /predecir) consumidos por Spring Boot para
# poblar "estimacion_mercado" al publicar lotes y ejecuta cada domingo a las 03:00 AM
# el ciclo de evaluación Champion-Challenger con intercambio atómico en memoria.

import logging
import threading
from contextlib import asynccontextmanager
from datetime import datetime, timezone

import pandas as pd
from apscheduler.schedulers.background import BackgroundScheduler
from apscheduler.triggers.cron import CronTrigger
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from train import (
    ArtefactoModelo,
    cargar_ultimo_artefacto,
    ejecutar_reentrenamiento_champion_challenger,
)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s - %(message)s",
)
logger = logging.getLogger("neto.ml.api")


# Controla la lectura concurrente y el reemplazo atómico del modelo en memoria
# Evita que las peticiones simultáneas a /predecir fallen durante una promoción
class GestorModeloActivo:
    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._artefacto: ArtefactoModelo | None = None

    def obtener(self) -> ArtefactoModelo | None:
        with self._lock:
            return self._artefacto

    def actualizar(self, nuevo_artefacto: ArtefactoModelo) -> None:
        with self._lock:
            self._artefacto = nuevo_artefacto


gestor_modelo = GestorModeloActivo()
scheduler = BackgroundScheduler(timezone="America/Mexico_City")


# Ejecuta el duelo semanal Champion-Challenger y actualiza el modelo si resulta ganador
def tarea_semanal_reentrenamiento() -> None:
    logger.info("Iniciando ventana semanal de reentrenamiento Champion-Challenger...")
    try:
        champion_actual = gestor_modelo.obtener()
        nuevo_champion = ejecutar_reentrenamiento_champion_challenger(champion_actual)
        if nuevo_champion is not None:
            gestor_modelo.actualizar(nuevo_champion)
    except Exception:
        logger.exception("Error inesperado durante el reentrenamiento semanal.")


# Inicializa el modelo desde /app/artifacts (o entrena v1 en frío) y activa el cron semanal
@asynccontextmanager
async def lifespan(_: FastAPI):
    artefacto_inicial = cargar_ultimo_artefacto()

    if artefacto_inicial is None:
        logger.info("Sin modelo previo en disco; ejecutando entrenamiento inicial...")
        artefacto_inicial = ejecutar_reentrenamiento_champion_challenger(None)

    if artefacto_inicial is not None:
        gestor_modelo.actualizar(artefacto_inicial)

    scheduler.add_job(
        tarea_semanal_reentrenamiento,
        trigger=CronTrigger(day_of_week="sun", hour=3, minute=0),
        id="reentrenamiento_semanal_neto",
        replace_existing=True,
    )
    scheduler.start()
    logger.info("Planificador semanal activo (domingos 03:00 America/Mexico_City).")

    try:
        yield
    finally:
        scheduler.shutdown(wait=False)


app = FastAPI(
    title="NETO ML Service",
    version="1.0.0",
    lifespan=lifespan,
)


# Contratos de entrada y salida REST alineados con RestClient en Spring Boot
class PrediccionRequest(BaseModel):
    id_producto: int = Field(..., gt=0)
    id_region: int = Field(..., gt=0)
    cantidad_lote: float = Field(..., gt=0)
    edad_producto_horas: float = Field(..., ge=0)


class BandaPrecioResponse(BaseModel):
    p25: float
    p50: float
    p75: float


class PrediccionResponse(BaseModel):
    precio_estimado: BandaPrecioResponse


# Reporta versión activa, fecha de entrenamiento y métricas al monitoreo políglota
@app.get("/health")
def health() -> dict:
    modelo = gestor_modelo.obtener()
    if modelo is None:
        return {
            "status": "degraded",
            "modelo_cargado": False,
        }

    return {
        "status": "ok",
        "modelo_cargado": True,
        "version": modelo.version,
        "entrenado_en": modelo.entrenado_en,
        "registros_entrenamiento": modelo.registros_entrenamiento,
        "metricas_validacion": modelo.metricas_validacion,
    }


# Calcula la banda de negociación (p25, p50, p75) para un lote recién publicado
@app.post("/predecir", response_model=PrediccionResponse)
def predecir(req: PrediccionRequest) -> PrediccionResponse:
    modelo = gestor_modelo.obtener()
    if modelo is None:
        raise HTTPException(status_code=503, detail="El modelo cuantílico aún no está disponible.")

    ahora = datetime.now(timezone.utc)
    df_entrada = pd.DataFrame(
        [
            {
                "id_producto": req.id_producto,
                "id_region": req.id_region,
                "cantidad_lote": req.cantidad_lote,
                "edad_producto_horas": req.edad_producto_horas,
                "mes": ahora.month,
                "dia_semana": ahora.isoweekday(),
            }
        ]
    )

    p25, p50, p75 = modelo.predecir_dataframe(df_entrada)

    return PrediccionResponse(
        precio_estimado=BandaPrecioResponse(
            p25=round(float(p25[0]), 2),
            p50=round(float(p50[0]), 2),
            p75=round(float(p75[0]), 2),
        )
    )