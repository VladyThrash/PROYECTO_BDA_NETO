# Orquestador CLI del módulo data para NETO.
# Ejecuta la carga inicial en dos pasadas entre PostgreSQL/PostGIS y Neo4j GDS:
#  Pasada 1: Alta de productores/cooperativas -> proyección de avales en Neo4j
#            -> cálculo inicial de TrustRank -> sincronización a PostgreSQL.
#  Pasada 2: Series climáticas + lotes/estimaciones/reportes (evaluados por
#            los triggers de b_reglas.sql) -> recálculo final de TrustRank
#            con historial de reportes -> sincronización final a PostgreSQL.

# Ejecución sobre sinteticos: POSTGRES_PORT=5433 python main.py sintetico --productores 75 --cooperativas 5 --dias 90 --lotes 65 --limpiar-neo4j
# Ejecución sobre csv: python main.py csv --csv-clima ./raw/conagua_veracruz.csv --csv-precios ./raw/sniim_pesca.csv

import argparse
import logging
from pathlib import Path
import sys
from typing import Any
import psycopg
from config import get_neo4j_driver, get_pg_connection
from extractors.csv_oficial import ExtractorCSVOficial
from extractors.sintetico import GeneradorSinteticoVeracruz
from loaders.neo4j_loader import Neo4jLoader
from loaders.postgres_loader import PostgresLoader


logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s | %(levelname)-7s | %(message)s",
    datefmt="%H:%M:%S",
)
log = logging.getLogger("neto.etl")


def _obtener_o_crear_productor_institucional(
    pg_loader: PostgresLoader,
    productos: list[dict[str, Any]],
    correo: str = "ingesta.oficial@neto.mx",
) -> int:
    # Recupera o crea de forma idempotente el actor institucional para CSV oficiales.
    with pg_loader.conn.cursor() as cur:
        cur.execute(
            "SELECT id_usuario FROM usuario WHERE correo_electronico = %s LIMIT 1",
            (correo,),
        )
        row = cur.fetchone()
        if row:
            return int(row[0])

    perfil = ExtractorCSVOficial.construir_perfil_productor_institucional(
        productos=productos,
        correo=correo,
    )
    registrados = pg_loader.registrar_productores([perfil])
    return int(registrados[0]["id_usuario"])


def _imprimir_resumen_auditoria(conn: psycopg.Connection) -> None:
    # Consulta el estado resultante en PostgreSQL tras ejecutar reglas y GDS.
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT estado_validacion::text, COUNT(*)
            FROM reporte_precio
            GROUP BY estado_validacion
            ORDER BY estado_validacion
            """
        )
        conteo_reportes = dict(cur.fetchall())

        cur.execute(
            """
            SELECT
                es_independiente,
                COUNT(*) AS total,
                ROUND(MIN(trust_score), 4) AS min_ts,
                ROUND(AVG(trust_score), 4) AS avg_ts,
                ROUND(MAX(trust_score), 4) AS max_ts
            FROM producer
            GROUP BY es_independiente
            ORDER BY es_independiente
            """
        )
        perfiles_trust = cur.fetchall()

        cur.execute("SELECT COUNT(*) FROM vw_ofertas_activas")
        ofertas_activas = int(cur.fetchone()[0])

        cur.execute("SELECT COUNT(*) FROM vw_dataset_ml")
        filas_ml = int(cur.fetchone()[0])

    log.info("=" * 64)
    log.info("RESUMEN DE AUDITORÍA POST-SINCRONIZACIÓN")
    log.info("-" * 64)
    log.info(
        "Reportes clasificados por trigger -> aprobado: %s | sombra: %s | cuarentena: %s",
        conteo_reportes.get("aprobado", 0),
        conteo_reportes.get("sombra", 0),
        conteo_reportes.get("cuarentena", 0),
    )
    for es_indep, total, min_ts, avg_ts, max_ts in perfiles_trust:
        tipo = "Independientes" if es_indep else "Cooperativistas"
        log.info(
            "TrustScore %-15s (n=%2d) -> min: %.4f | prom: %.4f | max: %.4f",
            tipo,
            total,
            float(min_ts),
            float(avg_ts),
            float(max_ts),
        )
    log.info(
        "Vistas listas -> vw_ofertas_activas: %d lotes | vw_dataset_ml: %d registros",
        ofertas_activas,
        filas_ml,
    )
    log.info("=" * 64)


def ejecutar_pipeline_sintetico(args: argparse.Namespace) -> None:
    pg_conn = get_pg_connection(autocommit=False)
    neo4j_driver = get_neo4j_driver()

    try:
        pg_loader = PostgresLoader(pg_conn)
        neo_loader = Neo4jLoader(neo4j_driver)
        generador = GeneradorSinteticoVeracruz(seed=args.seed)

        # PASO 0: Lectura de catálogos semilla y preparación de Neo4j
        log.info("[1/5] Leyendo catálogos semilla desde PostgreSQL...")
        id_sys_admin = pg_loader.obtener_admin_raiz()
        regiones = pg_loader.obtener_regiones()
        productos = pg_loader.obtener_productos()

        if not regiones or not productos:
            raise RuntimeError(
                "Las tablas 'region' o 'producto' están vacías. "
                "Verifica la ejecución de 05_semilla.sql."
            )

        if args.limpiar_neo4j:
            log.info("      Limpiando nodos y relaciones previas en Neo4j...")
            neo_loader.limpiar_grafo()

        neo_loader.sincronizar_catalogos(regiones=regiones, productos=productos)
        log.info(
            "      Catálogos sincronizados (%d regiones, %d productos).",
            len(regiones),
            len(productos),
        )

        # PASADA 1: Actores, cooperativas y peso estructural inicial (TrustRank)
        log.info(
            "[2/5] Generando y registrando %d productores y %d cooperativas...",
            args.productores,
            args.cooperativas,
        )
        planes_prod, planes_coop = generador.preparar_actores_y_cooperativas(
            productos=productos,
            n_productores=args.productores,
            n_cooperativas=args.cooperativas,
        )
        productores_reg = pg_loader.registrar_productores(planes_prod)
        coops_listas = generador.vincular_ids_cooperativas(productores_reg, planes_coop)
        coops_creadas = pg_loader.registrar_cooperativas(
            cooperativas=coops_listas,
            id_sys_admin=id_sys_admin,
        )
        log.info(
            "      Registrados %d productores y %d cooperativas verificadas.",
            len(productores_reg),
            len(coops_creadas),
        )

        log.info("[3/5] Pasada 1 de confianza: proyectando avales en Neo4j GDS...")
        snapshot_inicial = pg_loader.extraer_snapshot_grafo()
        neo_loader.sincronizar_snapshot(snapshot_inicial)
        scores_iniciales = neo_loader.calcular_trust_scores()
        actualizados_p1 = pg_loader.sincronizar_trust_scores(scores_iniciales)
        log.info(
            "      TrustScores iniciales sincronizados en PostgreSQL (%d productores).",
            actualizados_p1,
        )

        # PASADA 2: Clima, lotes, estimaciones y cierres evaluados por triggers
        log.info(
            "[4/5] Generando %d días de clima y actividad comercial...",
            args.dias,
        )
        clima_registros, mapa_alertas = generador.generar_contexto_climatico(
            regiones=regiones,
            dias_historial=args.dias,
        )
        n_clima = pg_loader.cargar_contexto_climatico(clima_registros)

        lotes_payload = generador.generar_lotes_y_reportes(
            productores_registrados=productores_reg,
            cooperativas_creadas=coops_creadas,
            regiones=regiones,
            productos=productos,
            mapa_alertas=mapa_alertas,
            dias_historial=args.dias,
            lotes_por_productor=args.lotes,
        )
        resumen_tx = pg_loader.cargar_lotes_y_reportes(lotes_payload)
        log.info(
            "      Insertados %d registros climáticos, %d lotes, %d estimaciones y %d reportes.",
            n_clima,
            resumen_tx["lotes"],
            resumen_tx["estimaciones"],
            resumen_tx["reportes"],
        )

        # RECÁLCULO FINAL: Retroalimentación de historial hacia Neo4j -> Postgres
        log.info("[5/5] Pasada 2 de confianza: recalculando TrustRank con historial...")
        snapshot_final = pg_loader.extraer_snapshot_grafo()
        neo_loader.sincronizar_snapshot(snapshot_final)
        scores_finales = neo_loader.calcular_trust_scores()
        actualizados_p2 = pg_loader.sincronizar_trust_scores(scores_finales)
        log.info(
            "      TrustScores finales actualizados en PostgreSQL (%d productores).",
            actualizados_p2,
        )

        _imprimir_resumen_auditoria(pg_conn)
        # Confirmar todos los cambios en PostgreSQL antes de cerrar la sesión
        pg_conn.commit()
    finally:
        pg_conn.close()
        neo4j_driver.close()


def ejecutar_ingesta_csv(args: argparse.Namespace) -> None:
    # Flujo alternativo para ingesta de reportes oficiales en formato CSV.
    pg_conn = get_pg_connection(autocommit=False)
    try:
        pg_loader = PostgresLoader(pg_conn)
        regiones = pg_loader.obtener_regiones()
        productos = pg_loader.obtener_productos()
        id_institucional = _obtener_o_crear_productor_institucional(pg_loader, productos)

        extractor = ExtractorCSVOficial(
            regiones=regiones,
            productos=productos,
            id_productor_institucional=id_institucional,
        )

        if args.csv_clima:
            ruta_clima = Path(args.csv_clima)
            log.info("Ingiriendo clima oficial desde %s...", ruta_clima)
            registros_clima = extractor.extraer_contexto_climatico(ruta_clima)
            insertados = pg_loader.cargar_contexto_climatico(registros_clima)
            log.info("Registros climáticos insertados: %d", insertados)

        if args.csv_precios:
            ruta_precios = Path(args.csv_precios)
            log.info("Ingiriendo precios/capturas oficiales desde %s...", ruta_precios)
            lotes, stats = extractor.extraer_lotes_y_reportes(ruta_precios)
            resumen = pg_loader.cargar_lotes_y_reportes(lotes)
            log.info("Estadísticas de mapeo CSV: %s | Cargados: %s", stats, resumen)

        # Confirmar todos los cambios en PostgreSQL antes de cerrar la sesión
        pg_conn.commit()
    finally:
        pg_conn.close()


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Orquestador ETL políglota (PostgreSQL/PostGIS + Neo4j GDS) para NETO."
    )
    subparsers = parser.add_subparsers(dest="comando", required=False)

    # Subcomando principal: generación sintética (por defecto si no se pasa subcomando)
    p_sint = subparsers.add_parser(
        "sintetico",
        help="Genera población sintética de Veracruz y sincroniza TrustRank en 2 pasadas.",
    )
    p_sint.add_argument("--productores", type=int, default=30, help="Número de productores (default: 30)")
    p_sint.add_argument("--cooperativas", type=int, default=4, help="Número de cooperativas (default: 4)")
    p_sint.add_argument("--dias", type=int, default=30, help="Días de historial climático y comercial (default: 30)")
    p_sint.add_argument("--lotes", type=int, default=8, help="Lotes generados por productor (default: 8)")
    p_sint.add_argument("--seed", type=int, default=42, help="Semilla aleatoria reproducible (default: 42)")
    p_sint.add_argument(
        "--limpiar-neo4j",
        action="store_true",
        help="Elimina el grafo previo en Neo4j antes de sincronizar.",
    )

    # Subcomando futuro: ingesta de archivos CSV gubernamentales
    p_csv = subparsers.add_parser(
        "csv",
        help="Carga reportes históricos oficiales (CONAPESCA/SNIIM/CONAGUA) desde CSV.",
    )
    p_csv.add_argument("--csv-precios", type=str, help="Ruta al CSV de precios/capturas")
    p_csv.add_argument("--csv-clima", type=str, help="Ruta al CSV meteorológico")

    args = parser.parse_args()
    if args.comando is None:
        return parser.parse_args(["sintetico"])
    return args


# Disparar toda la carga
argumentos = parse_args()
try:
    if argumentos.comando == "csv":
        if not argumentos.csv_precios and not argumentos.csv_clima:
            log.error("Debes especificar al menos --csv-precios o --csv-clima.")
            sys.exit(1)
        ejecutar_ingesta_csv(argumentos)
    else:
        ejecutar_pipeline_sintetico(argumentos)
except Exception as exc:
    log.exception("Error fatal durante la ejecución del pipeline ETL: %s", exc)
    sys.exit(1)