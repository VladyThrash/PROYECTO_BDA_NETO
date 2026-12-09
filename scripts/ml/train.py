# Entrenamiento de estimación cuantílica de precios (Capa ML de Neto)
# Este script extrae los reportes validados desde "vw_dataset_ml", pondera cada
# observación según el TrustScore calculado en Neo4j GDS y entrena 3 modelos
# Gradient Boosting para predecir la banda (p25, p50, p75) que alimenta a
# "estimacion_mercado" y evita el Cold Start en los triggers de PostgreSQL.
# (By brujo hechicero mágico :0)

import os
from datetime import datetime, timezone
from pathlib import Path
import joblib
import numpy as np
import pandas as pd
import psycopg
from sklearn.compose import ColumnTransformer
from sklearn.ensemble import GradientBoostingRegressor
from sklearn.impute import SimpleImputer
from sklearn.metrics import mean_absolute_error
from sklearn.model_selection import train_test_split
from sklearn.preprocessing import OneHotEncoder


# Definició de features y cuantiles de objetivo
# Catálogos discretos: se codifican con One-Hot para no asumir orden numérico entre IDs
FEATURES_CATEGORICAS = ["id_producto", "id_region"]

# Variables continuas y temporales que explican elasticidad por volumen, frescura y clima
FEATURES_NUMERICAS = [
    "cantidad_vendida",
    "edad_producto_horas",
    "temperatura_celsius",
    "precipitacion_mm",
    "velocidad_viento",
    "alerta_meteorologica",
    "mes",
    "dia_semana",
]

TARGET = "precio_unitario_cierre"

# Deben coincidir exactamente con los atributos de "precio_estimado_type" en PostgreSQL
QUANTILES = {
    "p25": 0.25,  # Piso conservador (debajo de esto entra en 'sombra' o 'cuarentena')
    "p50": 0.50,  # Mediana esperada del mercado
    "p75": 0.75,  # Techo esperado (arriba de esto se audita por posible especulación)
}


def obtener_conexion() -> psycopg.Connection:
    # Abre conexión hacia PostgreSQL usando variables de entorno (Docker o local).
    return psycopg.connect(
        host=os.getenv("POSTGRES_HOST", "localhost"),
        port=int(os.getenv("POSTGRES_PORT", "5433")),
        dbname=os.getenv("POSTGRES_DB", "neto_db"),
        user=os.getenv("POSTGRES_USER", "neto_user"),
        password=os.getenv("POSTGRES_PASSWORD", "neto_pass"),
    )


def cargar_dataset() -> pd.DataFrame:
    # Consulta la vista vw_dataset_ml (que ya filtra únicamente reportes 'aprobado').
    query = """
        SELECT
            precio_unitario_cierre,
            cantidad_vendida,
            fecha_cierre,
            peso_confianza_aplicado,
            id_producto,
            edad_producto_horas,
            id_region,
            temperatura_celsius,
            precipitacion_mm,
            velocidad_viento,
            alerta_meteorologica
        FROM vw_dataset_ml
        WHERE precio_unitario_cierre IS NOT NULL
          AND id_producto IS NOT NULL
          AND id_region IS NOT NULL
    """
    with obtener_conexion() as conn:
        with conn.cursor() as cur:
            cur.execute(query)
            columnas = [desc.name for desc in cur.description]
            filas = cur.fetchall()

    df = pd.DataFrame(filas, columns=columnas)
    if df.empty:
        raise RuntimeError("vw_dataset_ml está vacía: no hay reportes aprobados para entrenar.")

    # PostgreSQL devuelve NUMERIC como objetos Decimal de Python; los pasamos a float
    # porque NumPy y Scikit-Learn no operan directamente sobre Decimal
    cols_float = [
        TARGET,
        "cantidad_vendida",
        "peso_confianza_aplicado",
        "edad_producto_horas",
        "temperatura_celsius",
        "precipitacion_mm",
        "velocidad_viento",
    ]
    for col in cols_float:
        df[col] = pd.to_numeric(df[col], errors="coerce")

    df["id_producto"] = df["id_producto"].astype(int)
    df["id_region"] = df["id_region"].astype(int)
    df["alerta_meteorologica"] = df["alerta_meteorologica"].fillna(False).astype(int)

    # Extraemos estacionalidad básica (mes y día de la semana) desde fecha_cierre
    fechas = pd.to_datetime(df["fecha_cierre"], utc=True)
    df["mes"] = fechas.dt.month.astype(int)
    df["dia_semana"] = fechas.dt.dayofweek.astype(int)

    return df


def construir_preprocesador() -> ColumnTransformer:
    # Construye el transformador que se guardará junto con los modelos para evitar drift.
    return ColumnTransformer(
        transformers=[
            (
                "cat",
                # handle_unknown='ignore' evita que el servicio truene si en el futuro
                # se da de alta una especie o región nueva antes de reentrenar
                OneHotEncoder(handle_unknown="ignore", sparse_output=False),
                FEATURES_CATEGORICAS,
            ),
            (
                "num",
                # Si algún lote histórico no tuvo estación meteorológica cercana, imputa mediana
                SimpleImputer(strategy="median"),
                FEATURES_NUMERICAS,
            ),
        ]
    )


def entrenar_y_guardar(model_path: str | None = None) -> dict:
    # Evalúa métricas en holdout, reentrena con el 100% de datos y serializa el .joblib.
    ruta_salida = Path(model_path or os.getenv("MODEL_PATH", "/app/artifacts/modelo_precios.joblib"))
    ruta_salida.parent.mkdir(parents=True, exist_ok=True)

    df = cargar_dataset()
    X = df[FEATURES_CATEGORICAS + FEATURES_NUMERICAS]
    y = df[TARGET].to_numpy(dtype=float)

    # Usamos el TrustScore (Neo4j) como peso muestral: los reportes de productores con
    # alta reputación pesan más en la regresión que los de cuentas recién creadas
    pesos = (
        df["peso_confianza_aplicado"]
        .fillna(0.15)
        .clip(lower=0.05, upper=1.0)
        .to_numpy(dtype=float)
    )

    # Validación 80/20 para tener métricas reales de desempeño antes de empacar
    X_train, X_val, y_train, y_val, w_train, _ = train_test_split(
        X, y, pesos, test_size=0.20, random_state=42
    )
    prep_val = construir_preprocesador()
    X_train_t = prep_val.fit_transform(X_train)
    X_val_t = prep_val.transform(X_val)

    preds_val = {}
    for nombre, alpha in QUANTILES.items():
        gbr = GradientBoostingRegressor(
            loss="quantile",
            alpha=alpha,
            n_estimators=180,
            max_depth=4,
            learning_rate=0.06,
            subsample=0.85,
            random_state=42,  # Ya quiero leer esta novela
        )
        gbr.fit(X_train_t, y_train, sample_weight=w_train)
        preds_val[nombre] = gbr.predict(X_val_t)

    mae_p50 = float(mean_absolute_error(y_val, preds_val["p50"]))
    # Porcentaje de ventas reales que cayeron dentro de la banda [p25, p75] (ideal ~0.50)
    cobertura_iqr = float(np.mean((y_val >= preds_val["p25"]) & (y_val <= preds_val["p75"])))

    # Entrenamiento definitivo sobre el 100% del historial aprobado
    preprocesador_final = construir_preprocesador()
    X_full_t = preprocesador_final.fit_transform(X)

    modelos_finales = {}
    for nombre, alpha in QUANTILES.items():
        gbr = GradientBoostingRegressor(
            loss="quantile",
            alpha=alpha,
            n_estimators=180,
            max_depth=4,
            learning_rate=0.06,
            subsample=0.85,
            random_state=42,
        )
        gbr.fit(X_full_t, y, sample_weight=pesos)
        modelos_finales[nombre] = gbr

    # Empaquetamos preprocesador + modelos + metadatos en un solo artefacto atómico
    artefacto = {
        "version": "gbr-quantile-v1",
        "entrenado_en": datetime.now(timezone.utc).isoformat(),
        "registros_entrenamiento": int(len(df)),
        "metricas_validacion": {
            "mae_p50_mxn": round(mae_p50, 2),
            "cobertura_banda_p25_p75": round(cobertura_iqr, 4),
        },
        "features_categoricas": FEATURES_CATEGORICAS,
        "features_numericas": FEATURES_NUMERICAS,
        "preprocesador": preprocesador_final,
        "modelos": modelos_finales,
    }

    joblib.dump(artefacto, ruta_salida)
    return {
        "ruta": str(ruta_salida),
        "version": artefacto["version"],
        "entrenado_en": artefacto["entrenado_en"],
        "registros_entrenamiento": artefacto["registros_entrenamiento"],
        "metricas_validacion": artefacto["metricas_validacion"],
    }


if __name__ == "__main__":
    resumen = entrenar_y_guardar()
    print(f"Modelo entrenado y guardado en {resumen['ruta']}")
    print(f"Registros: {resumen['registros_entrenamiento']} | Métricas: {resumen['metricas_validacion']}")