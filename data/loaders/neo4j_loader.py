# Capa de persistencia orientada a grafos para el módulo data.
# Sincroniza entidades y avales desde PostgreSQL hacia Neo4j mediante UNWIND
# y ejecuta el cálculo de TrustRank con Graph Data Science (GDS).

import json
from pathlib import Path
import re
from typing import Any
from neo4j import Driver
from config import NEO4J_SCRIPTS_DIR


def _parse_cypher_statements(raw_script: str) -> list[str]:
    # Elimina comentarios de línea '//' y divide sentencias separadas por ';'.
    sin_comentarios = re.sub(r"//.*$", "", raw_script, flags=re.MULTILINE)
    return [stmt.strip() for stmt in sin_comentarios.split(";") if stmt.strip()]


class Neo4jLoader:
    def __init__(self, driver: Driver, database: str = "neo4j") -> None:
        self.driver = driver
        self.database = database

    # Utilidad de mantenimiento de catálogos
    def limpiar_grafo(self) -> None:
        # Elimina nodos y relaciones existentes (útil para reinicios sintéticos).
        with self.driver.session(database=self.database) as session:
            session.run("MATCH (n) DETACH DELETE n")

    def sincronizar_catalogos(
        self,
        regiones: list[dict[str, Any]],
        productos: list[dict[str, Any]],
    ) -> None:
        # Proyecta los nodos maestros Region y Producto desde PostgreSQL.
        with self.driver.session(database=self.database) as session:
            if regiones:
                session.run(
                    """
                    UNWIND $rows AS row
                    MERGE (r:Region {id_region: toInteger(row.id_region)})
                    SET r.nombre_region = row.nombre_region,
                        r.municipio = row.municipio,
                        r.estado = row.estado
                    """,
                    rows=regiones,
                )

            if productos:
                session.run(
                    """
                    UNWIND $rows AS row
                    MERGE (pr:Producto {id_producto: toInteger(row.id_producto)})
                    SET pr.nombre_producto = row.nombre_producto,
                        pr.producto_base = row.producto_base,
                        pr.categoria = row.nombre_categoria
                    """,
                    rows=productos,
                )

    # Sincronizacón de topología y reputación desde postgres
    def sincronizar_snapshot(self, snapshot: dict[str, list[dict[str, Any]]]) -> dict[str, int]:
        # Recibe el diccionario generado por PostgresLoader.extraer_snapshot_grafo()
        # y actualiza nodos y relaciones en lote mediante UNWIND.
        
        cooperativas = snapshot.get("cooperativas", [])
        productores = snapshot.get("productores", [])
        membresias = snapshot.get("membresias", [])
        operaciones = snapshot.get("operaciones_region", [])
        producciones = snapshot.get("producciones", [])

        with self.driver.session(database=self.database) as session:
            # Cooperativas
            if cooperativas:
                session.run(
                    """
                    UNWIND $rows AS row
                    MERGE (c:Cooperativa {id_cooperativa: toInteger(row.id_cooperativa)})
                    SET c.estado_validacion = row.estado_validacion
                    """,
                    rows=cooperativas,
                )

            # Productores
            if productores:
                session.run(
                    """
                    UNWIND $rows AS row
                    MERGE (p:Productor {id_usuario: toInteger(row.id_usuario)})
                    SET p.es_independiente = row.es_independiente,
                        p.reportes_aprobados = toInteger(row.reportes_aprobados),
                        p.reportes_cuarentena = toInteger(row.reportes_cuarentena)
                    """,
                    rows=productores,
                )

            # Afiliaciones activas y avales directivos
            # Limpiar AFILIADO_A previas para reflejar bajas o suspensiones
            session.run("MATCH (:Productor)-[r:AFILIADO_A]->(:Cooperativa) DELETE r")

            if membresias:
                membresias_serializables = [
                    {
                        "id_usuario": int(m["id_usuario"]),
                        "id_cooperativa": int(m["id_cooperativa"]),
                        "aprobado_por": int(m["aprobado_por"]) if m["aprobado_por"] is not None else None,
                        "fecha_resolucion": (
                            m["fecha_resolucion"].isoformat()
                            if m.get("fecha_resolucion") is not None
                            else None
                        ),
                    }
                    for m in membresias
                ]

                session.run(
                    """
                    UNWIND $rows AS row
                    MATCH (p:Productor {id_usuario: row.id_usuario})
                    MATCH (c:Cooperativa {id_cooperativa: row.id_cooperativa})
                    MERGE (p)-[rel:AFILIADO_A]->(c)
                    SET rel.fecha = row.fecha_resolucion
                    WITH p, row
                    WHERE row.aprobado_por IS NOT NULL
                      AND row.aprobado_por <> row.id_usuario
                    MATCH (admin:Productor {id_usuario: row.aprobado_por})
                    MERGE (p)-[aval:AVALADO_POR]->(admin)
                    SET aval.fecha = row.fecha_resolucion
                    """,
                    rows=membresias_serializables,
                )

            # Actividad operativa por región
            if operaciones:
                session.run(
                    """
                    UNWIND $rows AS row
                    MATCH (p:Productor {id_usuario: toInteger(row.id_usuario)})
                    MATCH (r:Region {id_region: toInteger(row.id_region)})
                    MERGE (p)-[op:OPERA_EN]->(r)
                    SET op.volumen_acumulado = toFloat(row.volumen_acumulado)
                    """,
                    rows=operaciones,
                )

            # Especialización productiva comprobada
            if producciones:
                session.run(
                    """
                    UNWIND $rows AS row
                    MATCH (p:Productor {id_usuario: toInteger(row.id_usuario)})
                    MATCH (pr:Producto {id_producto: toInteger(row.id_producto)})
                    MERGE (p)-[prod:PRODUCE]->(pr)
                    SET prod.reportes_validados = toInteger(row.reportes_validados)
                    """,
                    rows=producciones,
                )

        return {
            "cooperativas": len(cooperativas),
            "productores": len(productores),
            "membresias": len(membresias),
        }

    # Ejecución de GDS TrustRank y retorno de scores
    def _resolver_script_trust(self, script_path: Path | None = None) -> str:
        if script_path and script_path.exists():
            return script_path.read_text(encoding="utf-8")

        ruta = NEO4J_SCRIPTS_DIR / "b_trust_score.cypher"
        return ruta.read_text(encoding="utf-8")

    def calcular_trust_scores(self, script_path: Path | None = None) -> list[dict[str, Any]]:
        # Ejecuta las sentencias de b_trust_score.cypher sobre Neo4j GDS
        # y devuelve la lista [{'id_usuario': int, 'trust_score': float}, ...]
        # lista para enviarse a PostgresLoader.sincronizar_trust_scores().
        
        raw_cypher = self._resolver_script_trust(script_path)
        statements = _parse_cypher_statements(raw_cypher)
        payload_json: str | None = None

        with self.driver.session(database=self.database) as session:
            # Verificar que existan nodos semilla antes de proyectar GDS
            semillas_count = session.run(
                """
                MATCH (c:Cooperativa {estado_validacion: 'verificada'})
                RETURN count(c) AS total
                """
            ).single()["total"]

            if semillas_count == 0:
                # Sin cooperativas verificadas, asignar piso base 0.1500
                res = session.run(
                    """
                    MATCH (p:Productor)
                    SET p.trust_score = 0.1500,
                        p.ultima_actualizacion = datetime()
                    RETURN apoc.convert.toJson(
                        collect({id_usuario: p.id_usuario, trust_score: p.trust_score})
                    ) AS payload_postgres
                    """
                ).single()
                payload_json = res["payload_postgres"] if res else "[]"
            else:
                for stmt in statements:
                    result = session.run(stmt)
                    if "payload_postgres" in result.keys():
                        record = result.single()
                        if record and record["payload_postgres"]:
                            payload_json = record["payload_postgres"]
                    else:
                        result.consume()

        if not payload_json:
            return []

        return json.loads(payload_json)