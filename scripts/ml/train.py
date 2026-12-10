# Entrenamiento de estimación cuantílica de precios con validación Champion-Challenger
# Este script extrae los reportes aprobados desde PostgreSQL, pondera cada
# observación según "peso_confianza_aplicado" (calculado a partir del TrustScore de
# Neo4j GDS) y entrena 3 modelos Gradient Boosting para predecir la banda
# (p25, p50, p75), promoviendo la nueva versión solo si supera al modelo vigente.
# (By brujo hechicero mágico :0)

import json
import logging
import os
import re
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import joblib
import numpy as np
import pandas as pd
import psycopg
from sklearn.compose import ColumnTransformer
from sklearn.ensemble import GradientBoostingRegressor
from sklearn.metrics import mean_absolute_error
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import OneHotEncoder

logger = logging.getLogger("neto.ml.train")

MODEL_DIR = Path(os.getenv("MODEL_DIR", "/app/artifacts"))
MANIFEST_PATH = MODEL_DIR / "manifest.json"

COLUMNAS_CATEGORICAS = ["id_producto", "id_region"]
COLUMNAS_NUMERICAS = ["cantidad_lote", "edad_producto_horas", "mes", "dia_semana"]
COLUMNAS_FEATURES = COLUMNAS_CATEGORICAS + COLUMNAS_NUMERICAS

MIN_REGISTROS_ENTRENAMIENTO = int(os.getenv("ML_MIN_RECORDS", "100"))
COBERTURA_MIN_ACEPTABLE = 0.30
COBERTURA_MAX_ACEPTABLE = 0.75


# Contenedor serializable de los 3 modelos cuantílicos y sus métricas de validación
@dataclass
class ArtefactoModelo:
    version: str
    entrenado_en: str
    registros_entrenamiento: int
    metricas_validacion: dict[str, float]
    modelos_cuantiles: dict[str, Pipeline]

    # Predice la banda (p25, p50, p75) ordenando los cuantiles para evitar cruces
    def predecir_dataframe(self, df_features: pd.DataFrame) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        p25 = np.maximum(0.01, self.modelos_cuantiles["p25"].predict(df_features))
        p50 = np.maximum(0.01, self.modelos_cuantiles["p50"].predict(df_features))
        p75 = np.maximum(0.01, self.modelos_cuantiles["p75"].predict(df_features))

        bandas = np.sort(np.vstack([p25, p50, p75]), axis=0)
        return bandas[0], bandas[1], bandas[2]


# Construye la cadena de conexión a PostgreSQL a partir de las variables del entorno
def _obtener_dsn_postgres() -> str:
    host = os.getenv("POSTGRES_HOST", "postgres")
    port = os.getenv("POSTGRES_PORT", "5432")
    dbname = os.getenv("POSTGRES_DB", "neto_db")
    user = os.getenv("POSTGRES_USER", "neto_user")
    password = os.getenv("POSTGRES_PASSWORD", "")
    return f"host={host} port={port} dbname={dbname} user={user} password={password}"


# Extrae los reportes aprobados excluyendo registros en cuarentena o sombra
# Calcula la edad del producto en horas al cierre y recupera su peso de confianza
def extraer_datos_entrenamiento() -> pd.DataFrame:
    consulta_sql = """
        SELECT
            l.id_producto,
            l.id_region,
            l.cantidad_inicial::double precision AS cantidad_lote,
            GREATEST(
                0.0,
                EXTRACT(EPOCH FROM (rp.fecha_cierre - l.fecha_cosecha_captura)) / 3600.0
            )::double precision AS edad_producto_horas,
            EXTRACT(MONTH FROM rp.fecha_cierre)::int AS mes,
            EXTRACT(ISODOW FROM rp.fecha_cierre)::int AS dia_semana,
            rp.precio_unitario_cierre::double precision AS precio_objetivo,
            COALESCE(rp.peso_confianza_aplicado, 0.01)::double precision AS peso_confianza,
            rp.fecha_cierre
        FROM reporte_precio rp
        JOIN lote l ON l.id_lote = rp.id_lote
        WHERE rp.estado_validacion = CAST('aprobado' AS estado_validacion_reporte_enum)
          AND rp.precio_unitario_cierre > 0
        ORDER BY rp.fecha_cierre ASC
    """

    with psycopg.connect(_obtener_dsn_postgres()) as conn:
        with conn.cursor() as cur:
            cur.execute(consulta_sql)
            filas = cur.fetchall()
            columnas = [desc[0] for desc in cur.description]

    df = pd.DataFrame(filas, columns=columnas)
    logger.info("Registros aprobados extraídos desde PostgreSQL: %d", len(df))
    return df


# Define el flujo de codificación One-Hot para producto/región y el regresor cuantílico
def _crear_pipeline_cuantil(alpha: float) -> Pipeline:
    preprocesador = ColumnTransformer(
        transformers=[
            (
                "categoricas",
                OneHotEncoder(handle_unknown="ignore", sparse_output=False),
                COLUMNAS_CATEGORICAS,
            ),
            ("numericas", "passthrough", COLUMNAS_NUMERICAS),
        ]
    )

    regresor = GradientBoostingRegressor(
        loss="quantile",
        alpha=alpha,
        n_estimators=180,
        max_depth=4,
        learning_rate=0.06,
        subsample=0.85,
        random_state=42,
    )

    return Pipeline(
        steps=[
            ("preprocesador", preprocesador),
            ("regresor", regresor),
        ]
    )


# Calcula el error absoluto medio sobre p50 y la cobertura empírica dentro de [p25, p75]
# Ambos indicadores se ponderan por el TrustScore de cada observación de prueba
def evaluar_modelo(
    artefacto: ArtefactoModelo,
    X_val: pd.DataFrame,
    y_val: np.ndarray,
    w_val: np.ndarray,
) -> dict[str, Any]:
    p25_raw = artefacto.modelos_cuantiles["p25"].predict(X_val)
    p50_raw = artefacto.modelos_cuantiles["p50"].predict(X_val)
    p75_raw = artefacto.modelos_cuantiles["p75"].predict(X_val)

    monotonicidad_ok = bool(np.all((p25_raw <= p50_raw) & (p50_raw <= p75_raw)))
    p25, p50, p75 = artefacto.predecir_dataframe(X_val)

    mae_p50 = float(mean_absolute_error(y_val, p50, sample_weight=w_val))
    dentro_banda = (y_val >= p25) & (y_val <= p75)
    cobertura = float(np.average(dentro_banda, weights=w_val))

    return {
        "mae_p50_mxn": round(mae_p50, 2),
        "cobertura_banda_p25_p75": round(cobertura, 4),
        "monotonicidad_ok": monotonicidad_ok,
    }


# Compuerta de calidad Champion-Challenger: en arranque inicial promueve v1 de inmediato;
# en ciclos semanales posteriores exige cobertura calibrada y MAE menor o igual al vigente
def _challenger_supera_champion(
    metricas_challenger: dict[str, Any],
    metricas_champion: dict[str, Any] | None,
) -> tuple[bool, str]:
    if metricas_champion is None:
        return True, "Promoción inicial: no existía un modelo Champion previo."

    cobertura_new = metricas_challenger["cobertura_banda_p25_p75"]

    if not (COBERTURA_MIN_ACEPTABLE <= cobertura_new <= COBERTURA_MAX_ACEPTABLE):
        return (
            False,
            f"Cobertura fuera de rango aceptable ({cobertura_new:.4f} no está en "
            f"[{COBERTURA_MIN_ACEPTABLE}, {COBERTURA_MAX_ACEPTABLE}]).",
        )

    mae_new = metricas_challenger["mae_p50_mxn"]
    mae_old = metricas_champion["mae_p50_mxn"]

    if mae_new > mae_old:
        return (
            False,
            f"Degradación en MAE p50: Challenger={mae_new:.2f} MXN > Champion={mae_old:.2f} MXN.",
        )

    return (
        True,
        f"Challenger aprobado: MAE {mae_new:.2f} <= {mae_old:.2f} MXN y cobertura={cobertura_new:.4f}.",
    )


# Incrementa el sufijo numérico de versión (gbr-quantile-v1, gbr-quantile-v2, etc.)
def _siguiente_version(version_actual: str | None) -> str:
    if not version_actual:
        return "gbr-quantile-v1"
    coincidencia = re.search(r"v(\d+)$", version_actual)
    numero = int(coincidencia.group(1)) + 1 if coincidencia else 1
    return f"gbr-quantile-v{numero}"


# Serializa el artefacto promovido en /app/artifacts y actualiza manifest.json
def guardar_artefacto(artefacto: ArtefactoModelo) -> None:
    MODEL_DIR.mkdir(parents=True, exist_ok=True)
    archivo_modelo = MODEL_DIR / f"{artefacto.version}.joblib"

    joblib.dump(artefacto, archivo_modelo)

    manifiesto = {
        "version": artefacto.version,
        "archivo": archivo_modelo.name,
        "entrenado_en": artefacto.entrenado_en,
        "registros_entrenamiento": artefacto.registros_entrenamiento,
        "metricas_validacion": artefacto.metricas_validacion,
    }
    MANIFEST_PATH.write_text(json.dumps(manifiesto, indent=2), encoding="utf-8")
    logger.info("Artefacto persistido en %s", archivo_modelo)


# Recupera desde disco el último modelo promovido al iniciar o reiniciar el contenedor
def cargar_ultimo_artefacto() -> ArtefactoModelo | None:
    if not MANIFEST_PATH.exists():
        return None

    manifiesto = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    archivo_modelo = MODEL_DIR / manifiesto["archivo"]

    if not archivo_modelo.exists():
        logger.warning("Manifiesto encontrado pero falta el binario %s", archivo_modelo)
        return None

    artefacto: ArtefactoModelo = joblib.load(archivo_modelo)
    logger.info("Modelo cargado desde disco: %s", artefacto.version)
    return artefacto


# Orquesta la extracción cronológica 80/20, el entrenamiento ponderado por confianza
# y la comparación directa entre el candidato (Challenger) y el modelo activo (Champion)
def ejecutar_reentrenamiento_champion_challenger(
    champion_actual: ArtefactoModelo | None,
) -> ArtefactoModelo | None:
    df = extraer_datos_entrenamiento()

    if len(df) < MIN_REGISTROS_ENTRENAMIENTO:
        logger.warning(
            "Reentrenamiento omitido: registros insuficientes (%d < %d).",
            len(df),
            MIN_REGISTROS_ENTRENAMIENTO,
        )
        return None

    # Partición temporal estricta: 80% histórico para entrenar y 20% reciente para evaluar
    indice_corte = int(len(df) * 0.80)
    df_train = df.iloc[:indice_corte]
    df_val = df.iloc[indice_corte:]

    X_train = df_train[COLUMNAS_FEATURES]
    y_train = df_train["precio_objetivo"].to_numpy()
    w_train = df_train["peso_confianza"].to_numpy()

    X_val = df_val[COLUMNAS_FEATURES]
    y_val = df_val["precio_objetivo"].to_numpy()
    w_val = df_val["peso_confianza"].to_numpy()

    modelos_challenger: dict[str, Pipeline] = {}
    for nombre_cuantil, alpha in (("p25", 0.25), ("p50", 0.50), ("p75", 0.75)):
        pipeline = _crear_pipeline_cuantil(alpha)
        pipeline.fit(X_train, y_train, regresor__sample_weight=w_train)
        modelos_challenger[nombre_cuantil] = pipeline

    nueva_version = _siguiente_version(champion_actual.version if champion_actual else None)
    challenger = ArtefactoModelo(
        version=nueva_version,
        entrenado_en=datetime.now(timezone.utc).isoformat(),
        registros_entrenamiento=len(df_train),
        metricas_validacion={},
        modelos_cuantiles=modelos_challenger,
    )

    eval_challenger = evaluar_modelo(challenger, X_val, y_val, w_val)
    challenger.metricas_validacion = {
        "mae_p50_mxn": eval_challenger["mae_p50_mxn"],
        "cobertura_banda_p25_p75": eval_challenger["cobertura_banda_p25_p75"],
    }

    eval_champion: dict[str, Any] | None = None
    if champion_actual is not None:
        try:
            eval_champion = evaluar_modelo(champion_actual, X_val, y_val, w_val)
        except Exception as ex:
            logger.warning("No se pudo evaluar el Champion anterior en la nueva ventana: %s", ex)

    promover, motivo = _challenger_supera_champion(eval_challenger, eval_champion)

    if not promover:
        logger.warning("Challenger %s descartado. Motivo: %s", nueva_version, motivo)
        return None

    guardar_artefacto(challenger)
    logger.info("Nuevo Champion promovido (%s): %s", nueva_version, motivo)
    return challenger


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
    actual = cargar_ultimo_artefacto()
    ejecutar_reentrenamiento_champion_challenger(actual)