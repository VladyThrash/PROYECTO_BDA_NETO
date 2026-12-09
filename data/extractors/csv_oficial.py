# Adaptador ETL para ingerir reportes gubernamentales en CSV (CONAPESCA, SNIIM,
# CONAGUA/NASA POWER) y transformarlos al contrato exacto de PostgresLoader,
# garantizando compatibilidad con los triggers de b_reglas.sql.

from datetime import datetime, timedelta
from pathlib import Path
import re
from typing import Any
import unicodedata
from zoneinfo import ZoneInfo
import pandas as pd


TZ_MEXICO = ZoneInfo("America/Mexico_City")

# Diccionario de homologación: nombres comunes en reportes oficiales -> nombre_producto en catálogo semilla
ALIAS_PRODUCTOS_OFICIALES: dict[str, str] = {
    "JAIBA": "Jaiba azul entera fresca",
    "JAIBA AZUL": "Jaiba azul entera fresca",
    "PULPA DE JAIBA": "Pulpa de jaiba azul",
    "ROBALO": "Robalo blanco entero",
    "ROBALO BLANCO": "Robalo blanco entero",
    "HUACHINANGO": "Huachinango del Golfo entero",
    "GUACHINANGO": "Huachinango del Golfo entero",
    "SIERRA": "Sierra del Golfo entera",
    "CAMARON BLANCO": "Camarón blanco con cabeza",
    "CAMARON": "Camarón blanco con cabeza",
    "OSTION": "Ostión en concha (Arpilla)",
    "MOJARRA": "Mojarra tilapia fresca",
    "TILAPIA": "Mojarra tilapia fresca",
    "PULPO": "Pulpo veracruzano fresco",
    "ACAMAYA": "Acamaya de río fresca",
}

# Diccionario de homologación: municipios/oficinas de pesca -> nombre_region en PostGIS
ALIAS_REGIONES_OFICIALES: dict[str, str] = {
    "TAMIAHUA": "Laguna de Tamiahua",
    "TUXPAN": "Costa y Barra de Tuxpan",
    "BOCA DEL RIO": "Sistema Lagunar Mandinga - Antón Lizardo",
    "MANDINGA": "Sistema Lagunar Mandinga - Antón Lizardo",
    "ANTON LIZARDO": "Sistema Lagunar Mandinga - Antón Lizardo",
    "ALVARADO": "Sistema Lagunar de Alvarado",
    "CATEMACO": "Laguna de Sontecomapan y Costa de Los Tuxtlas",
    "SONTECOMAPAN": "Laguna de Sontecomapan y Costa de Los Tuxtlas",
}


def _normalizar_texto(texto: Any) -> str:
    # Elimina acentos, espacios extra y convierte a mayúsculas para cruces robustos.
    if pd.isna(texto):
        return ""
    s = str(texto).strip().upper()
    s = "".join(
        c for c in unicodedata.normalize("NFD", s) if unicodedata.category(c) != "Mn"
    )
    return re.sub(r"\s+", " ", s)


class ExtractorCSVOficial:
    # Transforma archivos CSV tabulares de dependencias públicas en estructuras
    # compatibles con PostgresLoader.cargar_lotes_y_reportes() y
    # PostgresLoader.cargar_contexto_climatico().

    def __init__(
        self,
        regiones: list[dict[str, Any]],
        productos: list[dict[str, Any]],
        id_productor_institucional: int,
    ) -> None:
        self.id_productor_institucional = int(id_productor_institucional)
        self.productos_por_id = {int(p["id_producto"]): p for p in productos}

        self._mapa_productos = self._construir_mapa_productos(productos)
        self._mapa_regiones = self._construir_mapa_regiones(regiones)

    # Índices de homologación (Texto Oficial -> Llave Foránea PostgreSQL)
    @staticmethod
    def _construir_mapa_productos(productos: list[dict[str, Any]]) -> dict[str, int]:
        por_nombre_canonico = {
            _normalizar_texto(p["nombre_producto"]): int(p["id_producto"])
            for p in productos
        }
        mapa = dict(por_nombre_canonico)

        for alias, canonico in ALIAS_PRODUCTOS_OFICIALES.items():
            clave_canonica = _normalizar_texto(canonico)
            if clave_canonica in por_nombre_canonico:
                mapa[_normalizar_texto(alias)] = por_nombre_canonico[clave_canonica]

        return mapa

    @staticmethod
    def _construir_mapa_regiones(regiones: list[dict[str, Any]]) -> dict[str, int]:
        por_nombre_canonico = {
            _normalizar_texto(r["nombre_region"]): int(r["id_region"])
            for r in regiones
        }
        mapa = dict(por_nombre_canonico)

        for r in regiones:
            clave_mun = _normalizar_texto(r.get("municipio", ""))
            if clave_mun and clave_mun not in mapa:
                mapa[clave_mun] = int(r["id_region"])

        for alias, canonico in ALIAS_REGIONES_OFICIALES.items():
            clave_canonica = _normalizar_texto(canonico)
            if clave_canonica in por_nombre_canonico:
                mapa[_normalizar_texto(alias)] = por_nombre_canonico[clave_canonica]

        return mapa

    @staticmethod
    def construir_perfil_productor_institucional(
        productos: list[dict[str, Any]],
        correo: str = "ingesta.oficial@neto.mx",
        capacidad_maxima: float = 50000.0,
    ) -> dict[str, Any]:
        # Genera el payload de un productor independiente institucional con alta
        # capacidad declarada para que los lotes históricos provenientes de CSV
        # pasen las validaciones de fun_lote_validar_insercion sin bloqueo por tope.
        
        return {
            "nombre": "Registro",
            "apellido_paterno": "Historico",
            "apellido_materno": "Oficial",
            "correo_electronico": correo,
            "telefono": "2290000001",
            "contrasena_hash": "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy",
            "activar_cuenta": True,
            "productos": [
                {
                    "id_producto": int(p["id_producto"]),
                    "capacidad_maxima_jornada": capacidad_maxima,
                }
                for p in productos
            ],
        }

    # Lectura y extracción de Lotes - Precios (SNIM / CONAPESCA) 
    def extraer_lotes_y_reportes(
        self,
        ruta_csv: Path,
        mapa_columnas: dict[str, str] | None = None,
        encoding: str = "utf-8",
        forzar_estado_aprobado: bool = True,
    ) -> tuple[list[dict[str, Any]], dict[str, int]]:
        #Convierte un CSV de precios/capturas oficiales en lotes y reportes.

        #Columnas lógicas esperadas tras aplicar `mapa_columnas`:
        #  - fecha (obligatoria): YYYY-MM-DD o DD/MM/YYYY
        #  - region (obligatoria): municipio u oficina pesquera
        #  - producto (obligatoria): nombre de especie/producto
        #  - precio_cierre (obligatoria): precio frecuente o promedio en MXN
        #  - cantidad (opcional): volumen en kg/cajas (default: 100.0)
        #  - precio_min (opcional): mapea a percentil p25 (estilo SNIIM)
        #  - precio_max (opcional): mapea a percentil p75 (estilo SNIIM)
        
        df = pd.read_csv(ruta_csv, encoding=encoding)
        if mapa_columnas:
            df = df.rename(columns=mapa_columnas)

        requeridas = {"fecha", "region", "producto", "precio_cierre"}
        faltantes = requeridas - set(df.columns)
        if faltantes:
            raise ValueError(f"Faltan columnas requeridas en {ruta_csv.name}: {faltantes}")

        lotes: list[dict[str, Any]] = []
        estadisticas = {"procesados": 0, "omitidos_mapeo": 0, "omitidos_invalidos": 0}

        for _, fila in df.iterrows():
            id_region = self._mapa_regiones.get(_normalizar_texto(fila["region"]))
            id_producto = self._mapa_productos.get(_normalizar_texto(fila["producto"]))

            if id_region is None or id_producto is None:
                estadisticas["omitidos_mapeo"] += 1
                continue

            try:
                fecha_base = pd.to_datetime(fila["fecha"], dayfirst=True).to_pydatetime()
                if fecha_base.tzinfo is None:
                    fecha_base = fecha_base.replace(hour=6, minute=0, tzinfo=TZ_MEXICO)

                precio_cierre = round(float(fila["precio_cierre"]), 2)
                cantidad = round(float(fila.get("cantidad", 100.0) or 100.0), 2)
            except (ValueError, TypeError):
                estadisticas["omitidos_invalidos"] += 1
                continue

            if precio_cierre <= 0 or cantidad <= 0:
                estadisticas["omitidos_invalidos"] += 1
                continue

            # Reconstruir secuencia temporal válida dentro de vida_util_horas
            info_prod = self.productos_por_id[id_producto]
            vida_util = int(info_prod.get("vida_util_horas") or 36)
            horas_cierre = min(6.0, vida_util * 0.25)

            fecha_cosecha = fecha_base
            fecha_pub = fecha_cosecha + timedelta(hours=1)
            fecha_est = fecha_pub + timedelta(minutes=15)
            fecha_cierre = fecha_cosecha + timedelta(hours=horas_cierre)

            # Si el CSV trae banda min/max (formato SNIIM), poblar estimacion_mercado
            estimacion: dict[str, Any] | None = None
            if "precio_min" in df.columns and "precio_max" in df.columns:
                if pd.notna(fila["precio_min"]) and pd.notna(fila["precio_max"]):
                    p_min = round(float(fila["precio_min"]), 2)
                    p_max = round(float(fila["precio_max"]), 2)
                    p25 = min(p_min, precio_cierre)
                    p75 = max(p_max, precio_cierre)
                    if p25 > 0:
                        estimacion = {
                            "fecha_hora_calculo": fecha_est,
                            "p25": p25,
                            "p50": precio_cierre,
                            "p75": p75,
                            "tendencia": "estable",
                            "variacion_porcentual": 0.0,
                            "nivel_demanda_relativa": "equilibrada",
                        }

            lotes.append(
                {
                    "id_usuario": self.id_productor_institucional,
                    "id_region": id_region,
                    "id_producto": id_producto,
                    "cantidad_inicial": cantidad,
                    "fecha_cosecha_captura": fecha_cosecha,
                    "fecha_publicacion": fecha_pub,
                    "estimacion": estimacion,
                    "reportes": [
                        {
                            "precio_unitario_cierre": precio_cierre,
                            "cantidad_vendida": cantidad,
                            "fecha_cierre": fecha_cierre,
                            "estado_validacion": "aprobado" if forzar_estado_aprobado else None,
                        }
                    ],
                }
            )
            estadisticas["procesados"] += 1

        lotes.sort(key=lambda x: x["fecha_publicacion"])
        return lotes, estadisticas

    # Lectura de series meteorológicas externas (CONAGUA / NASA POWER)
    def extraer_contexto_climatico(
        self,
        ruta_csv: Path,
        mapa_columnas: dict[str, str] | None = None,
        umbral_alerta_viento_kmh: float = 48.0,
    ) -> list[dict[str, Any]]:
        # Convierte un CSV meteorológico externo al formato de contexto_climatico.
        # Columnas lógicas esperadas: fecha_hora, region, temperatura, precipitacion, viento.
        
        df = pd.read_csv(ruta_csv)
        if mapa_columnas:
            df = df.rename(columns=mapa_columnas)

        registros: list[dict[str, Any]] = []
        for _, fila in df.iterrows():
            id_region = self._mapa_regiones.get(_normalizar_texto(fila["region"]))
            if id_region is None:
                continue

            ts = pd.to_datetime(fila["fecha_hora"]).to_pydatetime()
            if ts.tzinfo is None:
                ts = ts.replace(tzinfo=TZ_MEXICO)

            viento = round(float(fila["viento"]), 2)
            registros.append(
                {
                    "id_region": id_region,
                    "fecha_hora_registro": ts,
                    "temperatura_celsius": round(float(fila["temperatura"]), 2),
                    "precipitacion_mm": round(float(fila["precipitacion"]), 2),
                    "velocidad_viento": viento,
                    "alerta_meteorologica": viento >= umbral_alerta_viento_kmh,
                }
            )

        return registros