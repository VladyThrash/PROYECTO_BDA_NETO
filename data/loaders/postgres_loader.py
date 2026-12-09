# Capa de persistencia relacional y geoespacial para el módulo data.
# Ejecuta altas mediante los procedimientos almacenados de c_transacciones.sql
# y respeta el orden causal requerido por los triggers de b_reglas.sql.


from decimal import Decimal
from typing import Any

import psycopg
from psycopg.rows import dict_row


class PostgresLoader:
    def __init__(self, conn: psycopg.Connection) -> None:
        self.conn = conn

    # Lectura de catálogos semilla
    def obtener_admin_raiz(self, correo: str = "admin@neto.mx") -> int:
        with self.conn.cursor() as cur:
            cur.execute(
                """
                SELECT s.id_usuario
                FROM sys_admin s
                JOIN usuario u ON u.id_usuario = s.id_usuario
                WHERE u.correo_electronico = %s
                  AND u.estado_cuenta = 'activo'
                LIMIT 1
                """,
                (correo,),
            )
            row = cur.fetchone()
            if not row:
                raise RuntimeError(
                    f"No se encontró el SysAdmin activo '{correo}'. "
                    "Verifica que 05_semilla.sql se haya ejecutado."
                )
            return int(row[0])

    def obtener_regiones(self) -> list[dict[str, Any]]:
        with self.conn.cursor(row_factory=dict_row) as cur:
            cur.execute(
                """
                SELECT
                    id_region,
                    nombre_region,
                    municipio,
                    estado,
                    (centroide).latitud::float AS latitud,
                    (centroide).longitud::float AS longitud
                FROM region
                ORDER BY id_region
                """
            )
            return list(cur.fetchall())

    def obtener_productos(self) -> list[dict[str, Any]]:
        with self.conn.cursor(row_factory=dict_row) as cur:
            cur.execute(
                """
                SELECT
                    p.id_producto,
                    p.nombre_producto,
                    p.producto_base,
                    p.unidad_medida::text AS unidad_medida,
                    p.vida_util_horas,
                    cp.nombre_categoria
                FROM producto p
                JOIN categoria_producto cp ON cp.id_categoria = p.id_categoria
                WHERE p.activo = TRUE
                ORDER BY p.id_producto
                """
            )
            return list(cur.fetchall())


    # Actores, cooperativas y gobernanza vía SP's
    def registrar_productores(self, productores: list[dict[str, Any]]) -> list[dict[str, Any]]:
        # Registra productores con sp_registrar_productor, activa sus cuentas
        # y asigna su catálogo de productos/capacidades en productor_producto.
        
        registrados: list[dict[str, Any]] = []

        with self.conn.transaction():
            with self.conn.cursor() as cur:
                for prod in productores:
                    cur.execute(
                        "CALL sp_registrar_productor(%s, %s, %s, %s, %s, %s, NULL)",
                        (
                            prod["nombre"],
                            prod["apellido_paterno"],
                            prod["apellido_materno"],
                            prod["correo_electronico"],
                            prod["telefono"],
                            prod["contrasena_hash"],
                        ),
                    )
                    id_usuario = int(cur.fetchone()[0])

                    if prod.get("activar_cuenta", True):
                        cur.execute(
                            """
                            UPDATE usuario
                            SET estado_cuenta = 'activo'
                            WHERE id_usuario = %s
                            """,
                            (id_usuario,),
                        )

                    for item in prod.get("productos", []):
                        cur.execute(
                            """
                            INSERT INTO productor_producto (
                                id_usuario,
                                id_producto,
                                capacidad_maxima_jornada
                            )
                            VALUES (%s, %s, %s)
                            ON CONFLICT (id_usuario, id_producto) DO NOTHING
                            """,
                            (
                                id_usuario,
                                item["id_producto"],
                                item["capacidad_maxima_jornada"],
                            ),
                        )

                    enriquecido = dict(prod)
                    enriquecido["id_usuario"] = id_usuario
                    registrados.append(enriquecido)

        return registrados

    def registrar_cooperativas(
        self,
        cooperativas: list[dict[str, Any]],
        id_sys_admin: int,
    ) -> list[dict[str, Any]]:
        # Crea cooperativas, las valida con sp_validar_cooperativa (promoviendo al
        # productor fundador como presidente), registra especialidades y resuelve
        # las solicitudes de sus agremiados mediante sp_resolver_membresia.
        
        creadas: list[dict[str, Any]] = []

        with self.conn.transaction():
            with self.conn.cursor() as cur:
                for coop in cooperativas:
                    cur.execute(
                        """
                        INSERT INTO cooperativa (
                            codigo_registro_oficial,
                            nombre_cooperativa,
                            rfc,
                            estado_validacion
                        )
                        VALUES (%s, %s, %s, 'pendiente')
                        RETURNING id_cooperativa
                        """,
                        (
                            coop["codigo_registro_oficial"],
                            coop["nombre_cooperativa"],
                            coop["rfc"],
                        ),
                    )
                    id_coop = int(cur.fetchone()[0])
                    id_fundador = int(coop["id_fundador"])

                    cur.execute(
                        "CALL sp_validar_cooperativa(%s, %s, %s, %s)",
                        (id_coop, id_sys_admin, id_fundador, True),
                    )

                    for id_prod in coop.get("especialidades", []):
                        cur.execute(
                            """
                            INSERT INTO especialidad_cooperativa (id_cooperativa, id_producto)
                            VALUES (%s, %s)
                            ON CONFLICT (id_cooperativa, id_producto) DO NOTHING
                            """,
                            (id_coop, id_prod),
                        )

                    for id_miembro in coop.get("miembros_ids", []):
                        if int(id_miembro) == id_fundador:
                            continue

                        cur.execute(
                            """
                            INSERT INTO membresia_cooperativa (
                                id_usuario,
                                id_cooperativa,
                                estado_solicitud
                            )
                            VALUES (%s, %s, 'pendiente')
                            RETURNING id_membresia
                            """,
                            (id_miembro, id_coop),
                        )
                        id_membresia = int(cur.fetchone()[0])

                        cur.execute(
                            "CALL sp_resolver_membresia(%s, %s, %s)",
                            (id_membresia, id_fundador, True),
                        )

                    enriquecida = dict(coop)
                    enriquecida["id_cooperativa"] = id_coop
                    creadas.append(enriquecida)

        return creadas


    # Series climáticas y transacciones de mercado
    def cargar_contexto_climatico(self, registros: list[dict[str, Any]]) -> int:
        if not registros:
            return 0

        sql = """
            INSERT INTO contexto_climatico (
                id_region,
                fecha_hora_registro,
                temperatura_celsius,
                precipitacion_mm,
                velocidad_viento,
                alerta_meteorologica
            )
            VALUES (%s, %s, %s, %s, %s, %s)
        """
        filas = [
            (
                r["id_region"],
                r["fecha_hora_registro"],
                r["temperatura_celsius"],
                r["precipitacion_mm"],
                r["velocidad_viento"],
                r["alerta_meteorologica"],
            )
            for r in registros
        ]

        with self.conn.transaction():
            with self.conn.cursor() as cur:
                cur.executemany(sql, filas)

        return len(filas)

    def cargar_lotes_y_reportes(self, lotes: list[dict[str, Any]]) -> dict[str, int]:
        # Inserta cada lote en orden causal estricto para los triggers:
        # 1) lote -> 2) estimacion_mercado (si existe) -> 3) reporte_precio.
        
        resumen = {"lotes": 0, "estimaciones": 0, "reportes": 0}

        with self.conn.transaction():
            with self.conn.cursor() as cur:
                for lote in lotes:
                    cur.execute(
                        """
                        INSERT INTO lote (
                            id_usuario,
                            id_region,
                            id_producto,
                            cantidad_inicial,
                            fecha_cosecha_captura,
                            fecha_publicacion
                        )
                        VALUES (%s, %s, %s, %s, %s, %s)
                        RETURNING id_lote
                        """,
                        (
                            lote["id_usuario"],
                            lote["id_region"],
                            lote["id_producto"],
                            lote["cantidad_inicial"],
                            lote["fecha_cosecha_captura"],
                            lote["fecha_publicacion"],
                        ),
                    )
                    id_lote = int(cur.fetchone()[0])
                    resumen["lotes"] += 1

                    est = lote.get("estimacion")
                    if est is not None:
                        cur.execute(
                            """
                            INSERT INTO estimacion_mercado (
                                id_lote,
                                fecha_hora_calculo,
                                precio_estimado,
                                tendencia,
                                variacion_porcentual,
                                nivel_demanda_relativa
                            )
                            VALUES (
                                %s,
                                %s,
                                ROW(%s, %s, %s)::precio_estimado_type,
                                %s,
                                %s,
                                %s
                            )
                            """,
                            (
                                id_lote,
                                est["fecha_hora_calculo"],
                                est["p25"],
                                est["p50"],
                                est["p75"],
                                est["tendencia"],
                                est["variacion_porcentual"],
                                est["nivel_demanda_relativa"],
                            ),
                        )
                        resumen["estimaciones"] += 1

                    for rep in lote.get("reportes", []):
                        cur.execute(
                            """
                            INSERT INTO reporte_precio (
                                id_lote,
                                precio_unitario_cierre,
                                cantidad_vendida,
                                fecha_cierre,
                                estado_validacion
                            )
                            VALUES (%s, %s, %s, %s, %s)
                            """,
                            (
                                id_lote,
                                rep["precio_unitario_cierre"],
                                rep["cantidad_vendida"],
                                rep["fecha_cierre"],
                                rep.get("estado_validacion"),  # None -> clasifica el trigger
                            ),
                        )
                        resumen["reportes"] += 1

        return resumen


    # Sincronización bidireccional con Neo4j
    def sincronizar_trust_scores(self, scores: list[dict[str, Any]]) -> int:
        # Invoca sp_sincronizar_trust_scores pasando arreglos paralelos INT[]
        # y NUMERIC(5, 4)[] tal como quedó definido en c_transacciones.sql.
        
        if not scores:
            return 0

        usuarios = [int(item["id_usuario"]) for item in scores]
        valores = [
            Decimal(str(round(float(item["trust_score"]), 4)))
            for item in scores
        ]

        with self.conn.transaction():
            with self.conn.cursor() as cur:
                cur.execute(
                    "CALL sp_sincronizar_trust_scores(%s::int[], %s::numeric(5,4)[], NULL)",
                    (usuarios, valores),
                )
                row = cur.fetchone()
                return int(row[0]) if row and row[0] is not None else 0

    def extraer_snapshot_grafo(self) -> dict[str, list[dict[str, Any]]]:
        # Extrae el estado actual de entidades, avales y conteo de reportes
        # validados/cuarentena para proyectarlo hacia Neo4j.
        
        with self.conn.cursor(row_factory=dict_row) as cur:
            cur.execute(
                """
                SELECT
                    p.id_usuario,
                    p.es_independiente,
                    COALESCE(SUM(CASE WHEN r.estado_validacion = 'aprobado' THEN 1 ELSE 0 END), 0)::int
                        AS reportes_aprobados,
                    COALESCE(SUM(CASE WHEN r.estado_validacion = 'cuarentena' THEN 1 ELSE 0 END), 0)::int
                        AS reportes_cuarentena
                FROM producer p
                LEFT JOIN lote l ON l.id_usuario = p.id_usuario
                LEFT JOIN reporte_precio r ON r.id_lote = l.id_lote
                GROUP BY p.id_usuario, p.es_independiente
                ORDER BY p.id_usuario
                """
            )
            productores = list(cur.fetchall())

            cur.execute(
                """
                SELECT id_cooperativa, estado_validacion::text AS estado_validacion
                FROM cooperativa
                ORDER BY id_cooperativa
                """
            )
            cooperativas = list(cur.fetchall())

            cur.execute(
                """
                SELECT
                    id_usuario,
                    id_cooperativa,
                    aprobado_por,
                    estado_solicitud::text AS estado_solicitud,
                    fecha_resolucion
                FROM membresia_cooperativa
                WHERE estado_solicitud = 'verificada'
                """
            )
            membresias = list(cur.fetchall())

            cur.execute(
                """
                SELECT
                    l.id_usuario,
                    l.id_region,
                    SUM(l.cantidad_inicial)::float AS volumen_acumulado
                FROM lote l
                GROUP BY l.id_usuario, l.id_region
                """
            )
            operaciones_region = list(cur.fetchall())

            cur.execute(
                """
                SELECT
                    l.id_usuario,
                    l.id_producto,
                    COALESCE(SUM(CASE WHEN r.estado_validacion = 'aprobado' THEN 1 ELSE 0 END), 0)::int
                        AS reportes_validados
                FROM productor_producto pp
                JOIN lote l
                  ON l.id_usuario = pp.id_usuario
                 AND l.id_producto = pp.id_producto
                LEFT JOIN reporte_precio r ON r.id_lote = l.id_lote
                GROUP BY l.id_usuario, l.id_producto
                """
            )
            producciones = list(cur.fetchall())

        return {
            "productores": productores,
            "cooperativas": cooperativas,
            "membresias": membresias,
            "operaciones_region": operaciones_region,
            "producciones": producciones,
        }