package mx.uv.neto.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.uv.neto.dto.GobernanzaDtos.AvalResponse;
import mx.uv.neto.dto.GobernanzaDtos.CooperativaResponse;
import mx.uv.neto.dto.GobernanzaDtos.EmitirAvalRequest;
import mx.uv.neto.dto.GobernanzaDtos.MembresiaResponse;
import mx.uv.neto.dto.GobernanzaDtos.ProductoPerfilResponse;
import mx.uv.neto.dto.GobernanzaDtos.RecalculoTrustResponse;
import mx.uv.neto.dto.GobernanzaDtos.RegistrarProductoPerfilRequest;
import mx.uv.neto.dto.GobernanzaDtos.ReporteCuarentenaResponse;
import mx.uv.neto.dto.GobernanzaDtos.ResolverMembresiaRequest;
import mx.uv.neto.dto.GobernanzaDtos.ResolverReporteRequest;
import mx.uv.neto.dto.GobernanzaDtos.SolicitudMembresiaRequest;
import mx.uv.neto.dto.MercadoDtos.ReportePrecioResponse;
import mx.uv.neto.dto.GobernanzaDtos.CooperativaAdminResponse;
import mx.uv.neto.dto.GobernanzaDtos.ValidarCoopAdminRequest;
import mx.uv.neto.dto.GobernanzaDtos.PerfilProductorResumenResponse;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Values;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// GOBERNANZA POLÍGLOTA: PERFIL PRODUCTIVO, COOPERATIVAS, CUARENTENA Y GDS
@Slf4j
@Service
@RequiredArgsConstructor
public class GobernanzaService {

    private static final String PROYECCION_GDS = "neto_trust_graph";

    private final JdbcClient jdbcClient;
    private final Driver neo4jDriver;

    // Vincula un producto al perfil del productor y proyecta (:Productor)-[:PRODUCE]->(:Producto)
    @Transactional
    public ProductoPerfilResponse registrarProductoEnPerfil(
            Integer idUsuario,
            RegistrarProductoPerfilRequest req
    ) {
        ProductoMetaRow producto = jdbcClient.sql("""
                SELECT nombre_producto, unidad_medida::text AS unidad_medida
                FROM producto
                WHERE id_producto = :idProducto AND activo = TRUE
                """)
                .param("idProducto", req.idProducto())
                .query((rs, rowNum) -> new ProductoMetaRow(
                        rs.getString("nombre_producto"),
                        rs.getString("unidad_medida")
                ))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("El producto especificado no existe o está inactivo."));

        OffsetDateTime fechaAlta = jdbcClient.sql("""
                INSERT INTO productor_producto (
                    id_usuario,
                    id_producto,
                    capacidad_maxima_jornada
                )
                VALUES (
                    :idUsuario,
                    :idProducto,
                    :capacidad
                )
                ON CONFLICT (id_usuario, id_producto)
                DO UPDATE SET capacidad_maxima_jornada = EXCLUDED.capacidad_maxima_jornada
                RETURNING fecha_alta
                """)
                .param("idUsuario", idUsuario)
                .param("idProducto", req.idProducto())
                .param("capacidad", req.capacidadMaximaJornada(), Types.NUMERIC)
                .query(OffsetDateTime.class)
                .single();

        // Sincronizar relación productiva en Neo4j
        try (var session = neo4jDriver.session()) {
            session.run("""
                    MERGE (p:Productor {id_usuario: $idUsuario})
                    MERGE (prod:Producto {id_producto: $idProducto})
                    SET prod.nombre = $nombreProducto
                    MERGE (p)-[:PRODUCE]->(prod)
                    """, Values.parameters(
                    "idUsuario", idUsuario,
                    "idProducto", req.idProducto(),
                    "nombreProducto", producto.nombreProducto()
            ));
        } catch (Exception ex) {
            log.warn("No se pudo sincronizar relación PRODUCE en Neo4j: {}", ex.getMessage());
        }

        return new ProductoPerfilResponse(
                idUsuario,
                req.idProducto(),
                producto.nombreProducto(),
                producto.unidadMedida(),
                req.capacidadMaximaJornada(),
                fechaAlta
        );
    }

    // Lista productos habilitados directamente por el productor + especialidades de su cooperativa verificada
    @Transactional(readOnly = true)
    public List<ProductoPerfilResponse> listarProductosDePerfil(Integer idUsuario) {
        return jdbcClient.sql("""
                WITH productos_habilitados AS (
                    SELECT
                        pp.id_producto,
                        pp.capacidad_maxima_jornada,
                        pp.fecha_alta
                    FROM productor_producto pp
                    WHERE pp.id_usuario = :idUsuario

                    UNION

                    SELECT
                        ec.id_producto,
                        NULL::numeric AS capacidad_maxima_jornada,
                        m.fecha_resolucion AS fecha_alta
                    FROM membresia_cooperativa m
                    JOIN especialidad_cooperativa ec ON ec.id_cooperativa = m.id_cooperativa
                    WHERE m.id_usuario = :idUsuario
                      AND m.estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                      AND NOT EXISTS (
                          SELECT 1
                          FROM productor_producto pp2
                          WHERE pp2.id_usuario = :idUsuario
                            AND pp2.id_producto = ec.id_producto
                      )
                )
                SELECT
                    :idUsuario AS id_usuario,
                    p.id_producto,
                    p.nombre_producto,
                    p.unidad_medida::text AS unidad_medida,
                    ph.capacidad_maxima_jornada,
                    ph.fecha_alta
                FROM productos_habilitados ph
                JOIN producto p ON p.id_producto = ph.id_producto
                ORDER BY p.nombre_producto ASC
                """)
                .param("idUsuario", idUsuario)
                .query((rs, rowNum) -> new ProductoPerfilResponse(
                        rs.getInt("id_usuario"),
                        rs.getInt("id_producto"),
                        rs.getString("nombre_producto"),
                        rs.getString("unidad_medida"),
                        rs.getBigDecimal("capacidad_maxima_jornada"),
                        rs.getObject("fecha_alta", OffsetDateTime.class)
                ))
                .list();
    }

    // Lista las cooperativas verificadas y su conteo de socios activos
    @Transactional(readOnly = true)
    public List<CooperativaResponse> listarCooperativasVerificadas() {
        return jdbcClient.sql("""
                SELECT
                    c.id_cooperativa,
                    c.codigo_registro_oficial,
                    c.nombre_cooperativa,
                    c.rfc,
                    c.estado_validacion::text AS estado_validacion,
                    COUNT(m.id_membresia) FILTER (
                        WHERE m.estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                    ) AS miembros_verificados
                FROM cooperativa c
                LEFT JOIN membresia_cooperativa m ON m.id_cooperativa = c.id_cooperativa
                WHERE c.estado_validacion = CAST('verificada' AS estado_aprobacion_enum)
                GROUP BY c.id_cooperativa
                ORDER BY c.nombre_cooperativa
                """)
                .query((rs, rowNum) -> new CooperativaResponse(
                        rs.getInt("id_cooperativa"),
                        rs.getString("codigo_registro_oficial"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("rfc"),
                        rs.getString("estado_validacion"),
                        rs.getLong("miembros_verificados")
                ))
                .list();
    }

    // Registra solicitud de afiliación (validada por trg_membresia_validar_unicidad)
    @Transactional
    public MembresiaResponse solicitarMembresia(Integer idUsuario, SolicitudMembresiaRequest req) {
        Integer idMembresia = jdbcClient.sql("""
                INSERT INTO membresia_cooperativa (id_usuario, id_cooperativa)
                VALUES (:idUsuario, :idCoop)
                RETURNING id_membresia
                """)
                .param("idUsuario", idUsuario)
                .param("idCoop", req.idCooperativa())
                .query(Integer.class)
                .single();

        return obtenerMembresiaPorId(idMembresia);
    }

    // Lista solicitudes pendientes de la cooperativa dirigida por el COOP_ADMIN
    @Transactional(readOnly = true)
    public List<MembresiaResponse> listarSolicitudesPendientes(Integer idCoopAdmin) {
        Integer idCooperativa = obtenerCooperativaDeAdmin(idCoopAdmin);

        return jdbcClient.sql("""
                SELECT
                    m.id_membresia,
                    m.id_usuario,
                    CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno) AS nombre_productor,
                    m.id_cooperativa,
                    c.nombre_cooperativa,
                    m.estado_solicitud::text AS estado_solicitud,
                    m.fecha_solicitud,
                    m.fecha_resolucion
                FROM membresia_cooperativa m
                JOIN usuario u ON u.id_usuario = m.id_usuario
                JOIN cooperativa c ON c.id_cooperativa = m.id_cooperativa
                WHERE m.id_cooperativa = :idCoop
                  AND m.estado_solicitud = CAST('pendiente' AS estado_aprobacion_enum)
                ORDER BY m.fecha_solicitud ASC
                """)
                .param("idCoop", idCooperativa)
                .query((rs, rowNum) -> new MembresiaResponse(
                        rs.getInt("id_membresia"),
                        rs.getInt("id_usuario"),
                        rs.getString("nombre_productor"),
                        rs.getInt("id_cooperativa"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("estado_solicitud"),
                        rs.getObject("fecha_solicitud", OffsetDateTime.class),
                        rs.getObject("fecha_resolucion", OffsetDateTime.class)
                ))
                .list();
    }

    // Aprueba o rechaza membresía y proyecta (:Productor)-[:PERTENECE_A]->(:Cooperativa)
    @Transactional
    public MembresiaResponse resolverMembresia(
            Integer idCoopAdmin,
            Integer idMembresia,
            ResolverMembresiaRequest req
    ) {
        String estadoNormalizado = req.nuevoEstado().trim().toLowerCase(Locale.ROOT);
        if (!estadoNormalizado.equals("verificada") && !estadoNormalizado.equals("rechazada")) {
            throw new IllegalArgumentException("El estado de resolución debe ser 'verificada' o 'rechazada'.");
        }

        Integer idCooperativaAdmin = obtenerCooperativaDeAdmin(idCoopAdmin);

        // El trigger trg_membresia_sincronizar_estado actualiza producer.es_independiente automáticamente
        int filas = jdbcClient.sql("""
                UPDATE membresia_cooperativa
                SET estado_solicitud = CAST(:estado AS estado_aprobacion_enum),
                    aprobado_por = :aprobadoPor,
                    fecha_resolucion = NOW()
                WHERE id_membresia = :idMembresia
                  AND id_cooperativa = :idCoop
                  AND estado_solicitud = CAST('pendiente' AS estado_aprobacion_enum)
                """)
                .param("estado", estadoNormalizado)
                .param("aprobadoPor", idCoopAdmin)
                .param("idMembresia", idMembresia)
                .param("idCoop", idCooperativaAdmin)
                .update();

        if (filas == 0) {
            throw new IllegalStateException("La solicitud no existe, no está pendiente o pertenece a otra cooperativa.");
        }

        MembresiaResponse resuelta = obtenerMembresiaPorId(idMembresia);

        if ("verificada".equals(estadoNormalizado)) {
            jdbcClient.sql("""
                    INSERT INTO productor_producto (id_usuario, id_producto)
                    SELECT m.id_usuario, ec.id_producto
                    FROM membresia_cooperativa m
                    JOIN especialidad_cooperativa ec ON ec.id_cooperativa = m.id_cooperativa
                    WHERE m.id_membresia = :idMembresia
                    ON CONFLICT (id_usuario, id_producto) DO NOTHING
                    """)
                    .param("idMembresia", idMembresia)
                    .update();

            try (var session = neo4jDriver.session()) {
                session.run("""
                        MERGE (p:Productor {id_usuario: $idUsuario})
                        SET p.es_independiente = false
                        MERGE (c:Cooperativa {id_cooperativa: $idCoop})
                        SET c.nombre = $nombreCoop
                        MERGE (p)-[:AFILIADO_A]->(c)
                        """, Values.parameters(
                        "idUsuario", resuelta.idUsuario(),
                        "idCoop", resuelta.idCooperativa(),
                        "nombreCoop", resuelta.nombreCooperativa()
                ));
            } catch (Exception ex) {
                log.warn("No se pudo proyectar membresía en Neo4j: {}", ex.getMessage());
            }
        }

        return resuelta;
    }

    // Crea un enlace dirigido de confianza (:Productor)-[:AVALA]->(:Productor) en Neo4j
    @Transactional(readOnly = true)
    public AvalResponse emitirAval(Integer idAvalador, EmitirAvalRequest req) {
        if (idAvalador.equals(req.idProductorAvalado())) {
            throw new IllegalArgumentException("Un productor no puede avalarse a sí mismo.");
        }

        Long avaladoExiste = jdbcClient.sql("SELECT COUNT(*) FROM producer WHERE id_usuario = :id")
                .param("id", req.idProductorAvalado())
                .query(Long.class)
                .single();

        if (avaladoExiste == 0) {
            throw new IllegalArgumentException("El productor destino no existe.");
        }

        try (var session = neo4jDriver.session()) {
            session.run("""
                    MERGE (avalador:Productor {id_usuario: $idAvalador})
                    MERGE (avalado:Productor {id_usuario: $idAvalado})
                    MERGE (avalado)-[r:AVALADO_POR]->(avalador)
                    SET r.fecha_aval = datetime()
                    """, Values.parameters(
                    "idAvalador", idAvalador,
                    "idAvalado", req.idProductorAvalado()
            ));
        }

        return new AvalResponse(
                idAvalador,
                req.idProductorAvalado(),
                "Aval topológico registrado en el grafo de confianza.",
                OffsetDateTime.now()
        );
    }

    // Consulta los reportes retenidos en cuarentena por desviación de precio o tiempo
    @Transactional(readOnly = true)
    public List<ReporteCuarentenaResponse> listarReportesEnCuarentena() {
        return jdbcClient.sql("""
                SELECT
                    rp.id_reporte,
                    rp.id_lote,
                    l.id_usuario,
                    CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno) AS productor,
                    pr.trust_score,
                    p.nombre_producto,
                    r.nombre_region,
                    rp.precio_unitario_cierre,
                    (em.precio_estimado).p25 AS p25,
                    (em.precio_estimado).p50 AS p50,
                    (em.precio_estimado).p75 AS p75,
                    rp.cantidad_vendida,
                    rp.fecha_cierre,
                    rp.estado_validacion::text AS estado_validacion
                FROM reporte_precio rp
                JOIN lote l ON l.id_lote = rp.id_lote
                JOIN producer pr ON pr.id_usuario = l.id_usuario
                JOIN usuario u ON u.id_usuario = pr.id_usuario
                JOIN producto p ON p.id_producto = l.id_producto
                JOIN region r ON r.id_region = l.id_region
                LEFT JOIN LATERAL (
                    SELECT precio_estimado
                    FROM estimacion_mercado
                    WHERE id_lote = l.id_lote
                    ORDER BY fecha_hora_calculo DESC
                    LIMIT 1
                ) em ON TRUE
                WHERE rp.estado_validacion = CAST('cuarentena' AS estado_validacion_reporte_enum)
                ORDER BY rp.fecha_cierre DESC
                """)
                .query((rs, rowNum) -> new ReporteCuarentenaResponse(
                        rs.getInt("id_reporte"),
                        rs.getInt("id_lote"),
                        rs.getInt("id_usuario"),
                        rs.getString("productor"),
                        rs.getBigDecimal("trust_score"),
                        rs.getString("nombre_producto"),
                        rs.getString("nombre_region"),
                        rs.getBigDecimal("precio_unitario_cierre"),
                        rs.getBigDecimal("p25"),
                        rs.getBigDecimal("p50"),
                        rs.getBigDecimal("p75"),
                        rs.getBigDecimal("cantidad_vendida"),
                        rs.getObject("fecha_cierre", OffsetDateTime.class),
                        rs.getString("estado_validacion")
                ))
                .list();
    }

    // Dictamina un reporte en cuarentena ('aprobado' o 'sombra') y audita al SYS_ADMIN
    @Transactional
    public ReportePrecioResponse resolverReporteCuarentena(
            Integer idSysAdmin,
            Integer idReporte,
            ResolverReporteRequest req
    ) {
        String estadoNormalizado = req.nuevoEstado().trim().toLowerCase(Locale.ROOT);
        if (!estadoNormalizado.equals("aprobado") && !estadoNormalizado.equals("sombra")) {
            throw new IllegalArgumentException("El dictamen debe ser 'aprobado' o 'sombra'.");
        }

        ReportePrecioResponse actualizado = jdbcClient.sql("""
                UPDATE reporte_precio
                SET estado_validacion = CAST(:estado AS estado_validacion_reporte_enum)
                WHERE id_reporte = :idReporte
                  AND estado_validacion = CAST('cuarentena' AS estado_validacion_reporte_enum)
                RETURNING
                    id_reporte,
                    id_lote,
                    precio_unitario_cierre,
                    cantidad_vendida,
                    fecha_cierre,
                    tiempo_absorcion_horas,
                    estado_validacion::text AS estado_validacion,
                    peso_confianza_aplicado
                """)
                .param("estado", estadoNormalizado)
                .param("idReporte", idReporte)
                .query((rs, rowNum) -> new ReportePrecioResponse(
                        rs.getInt("id_reporte"),
                        rs.getInt("id_lote"),
                        rs.getBigDecimal("precio_unitario_cierre"),
                        rs.getBigDecimal("cantidad_vendida"),
                        rs.getObject("fecha_cierre", OffsetDateTime.class),
                        rs.getBigDecimal("tiempo_absorcion_horas"),
                        rs.getString("estado_validacion"),
                        rs.getBigDecimal("peso_confianza_aplicado")
                ))
                .optional()
                .orElseThrow(() -> new IllegalStateException("El reporte no existe o ya fue dictaminado."));

        if ("aprobado".equals(estadoNormalizado)) {
            jdbcClient.sql("""
                    UPDATE producer
                    SET total_reportes_validados = COALESCE(total_reportes_validados, 0) + 1
                    WHERE id_usuario = (SELECT id_usuario FROM lote WHERE id_lote = :idLote)
                    """)
                    .param("idLote", actualizado.idLote())
                    .update();
        }

        jdbcClient.sql("""
                UPDATE sys_admin
                SET fecha_ultima_auditoria = NOW()
                WHERE id_usuario = :idAdmin
                """)
                .param("idAdmin", idSysAdmin)
                .update();

        return actualizado;
    }

    // Ejecuta TrustRank (PageRank sembrado en cooperativas) en Neo4j GDS y sincroniza
    @Transactional
    public RecalculoTrustResponse recalcularTrustScoresGds() {
        List<ScoreCrudo> scoresCrudos = new ArrayList<>();

        try (var session = neo4jDriver.session()) {
            // Limpiar cualquier proyección previa en memoria
            session.run("CALL gds.graph.drop($nombre, false)", Values.parameters("nombre", PROYECCION_GDS));

            try {
                // Proyectar flujo de confianza:
                // 1. Cooperativa -> Productor (inversión de PERTENECE_A para propagar desde la semilla)
                // 2. Productor -> Productor (dirección natural de AVALA entre pares)
                session.run("""
                        MATCH (n)
                        WHERE n:Productor OR n:Cooperativa
                        OPTIONAL MATCH (n)<-[:AFILIADO_A]-(m:Productor)
                        WITH n, collect(DISTINCT m) AS miembros
                        OPTIONAL MATCH (n)<-[:AVALADO_POR]-(a:Productor)
                        WITH n, miembros, collect(DISTINCT a) AS avalados
                        WITH n, miembros + avalados AS destinos
                        UNWIND CASE WHEN size(destinos) = 0 THEN [null] ELSE destinos END AS destino
                        WITH gds.graph.project($nombre, n, destino) AS g
                        RETURN g.graphName AS graphName
                        """, Values.parameters("nombre", PROYECCION_GDS));

                // Ejecutar PageRank sembrado en nodos (:Cooperativa) como anclas institucionales
                var result = session.run("""
                        MATCH (c:Cooperativa)
                        WITH collect(c) AS semillas
                        CALL gds.pageRank.stream($nombre, {
                            maxIterations: 20,
                            dampingFactor: 0.85,
                            sourceNodes: semillas
                        })
                        YIELD nodeId, score
                        WITH gds.util.asNode(nodeId) AS nodo, score
                        WHERE nodo:Productor AND nodo.id_usuario IS NOT NULL
                        RETURN nodo.id_usuario AS idUsuario, score
                        """, Values.parameters("nombre", PROYECCION_GDS));

                while (result.hasNext()) {
                    var record = result.next();
                    scoresCrudos.add(new ScoreCrudo(
                            record.get("idUsuario").asInt(),
                            record.get("score").asDouble()
                    ));
                }
            } finally {
                session.run("CALL gds.graph.drop($nombre, false)", Values.parameters("nombre", PROYECCION_GDS));
            }
        }

        if (scoresCrudos.isEmpty()) {
            return new RecalculoTrustResponse(0, BigDecimal.ZERO, BigDecimal.ZERO, OffsetDateTime.now());
        }

        double maxScore = scoresCrudos.stream()
                .mapToDouble(ScoreCrudo::score)
                .max()
                .orElse(1.0);
        double divisor = maxScore > 0.0 ? maxScore : 1.0;

        BigDecimal minNormalizado = BigDecimal.ONE;
        BigDecimal maxNormalizado = BigDecimal.ZERO;
        List loteNeo4j = new ArrayList<>(scoresCrudos.size());

        for (ScoreCrudo item : scoresCrudos) {
            // Normalizar al dominio [0.0100, 1.0000] compatible con NUMERIC(5,4)
            double escalado = Math.max(0.01, Math.min(1.0, item.score() / divisor));
            BigDecimal trustScore = BigDecimal.valueOf(escalado).setScale(4, RoundingMode.HALF_UP);

            if (trustScore.compareTo(minNormalizado) < 0) {
                minNormalizado = trustScore;
            }
            if (trustScore.compareTo(maxNormalizado) > 0) {
                maxNormalizado = trustScore;
            }

            jdbcClient.sql("""
                    UPDATE producer
                    SET trust_score = :trustScore
                    WHERE id_usuario = :idUsuario
                    """)
                    .param("trustScore", trustScore)
                    .param("idUsuario", item.idUsuario())
                    .update();

            loteNeo4j.add(Map.of(
                    "idUsuario", item.idUsuario(),
                    "trustScore", trustScore.doubleValue()
            ));
        }

        // Persistir también el atributo trust_score calculado sobre los nodos (:Productor)
        try (var session = neo4jDriver.session()) {
            session.run("""
                    UNWIND $filas AS fila
                    MATCH (p:Productor {id_usuario: fila.idUsuario})
                    SET p.trust_score = fila.trustScore
                    """, Values.parameters("filas", loteNeo4j));
        }

        return new RecalculoTrustResponse(
                scoresCrudos.size(),
                minNormalizado,
                maxNormalizado,
                OffsetDateTime.now()
        );
    }

    // Métodos auxiliares internos de consulta y validación administrativa
    private Integer obtenerCooperativaDeAdmin(Integer idUsuario) {
        return jdbcClient.sql("""
                SELECT id_cooperativa
                FROM coop_admin
                WHERE id_usuario = :id AND estado_facultad_admin = TRUE
                """)
                .param("id", idUsuario)
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("No cuentas con facultades administrativas activas en ninguna cooperativa."));
    }

    private MembresiaResponse obtenerMembresiaPorId(Integer idMembresia) {
        return jdbcClient.sql("""
                SELECT
                    m.id_membresia,
                    m.id_usuario,
                    CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno) AS nombre_productor,
                    m.id_cooperativa,
                    c.nombre_cooperativa,
                    m.estado_solicitud::text AS estado_solicitud,
                    m.fecha_solicitud,
                    m.fecha_resolucion
                FROM membresia_cooperativa m
                JOIN usuario u ON u.id_usuario = m.id_usuario
                JOIN cooperativa c ON c.id_cooperativa = m.id_cooperativa
                WHERE m.id_membresia = :idMembresia
                """)
                .param("idMembresia", idMembresia)
                .query((rs, rowNum) -> new MembresiaResponse(
                        rs.getInt("id_membresia"),
                        rs.getInt("id_usuario"),
                        rs.getString("nombre_productor"),
                        rs.getInt("id_cooperativa"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("estado_solicitud"),
                        rs.getObject("fecha_solicitud", OffsetDateTime.class),
                        rs.getObject("fecha_resolucion", OffsetDateTime.class)
                ))
                .single();
    }

    private record ProductoMetaRow(String nombreProducto, String unidadMedida) {
    }

    private record ScoreCrudo(Integer idUsuario, double score) {
    }

    // Lista únicamente las cooperativas pendientes de validación junto con su solicitante COOP_ADMIN
    @Transactional(readOnly = true)
    public List<CooperativaAdminResponse> listarCooperativasParaAdmin() {
        return jdbcClient.sql("""
                SELECT
                    c.id_cooperativa,
                    c.codigo_registro_oficial,
                    c.nombre_cooperativa,
                    c.rfc,
                    c.estado_validacion::text AS estado_validacion,
                    ca.id_usuario AS id_usuario_admin,
                    NULLIF(CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno), '') AS nombre_admin,
                    u.correo_electronico AS correo_admin
                FROM cooperativa c
                LEFT JOIN coop_admin ca
                       ON ca.id_cooperativa = c.id_cooperativa
                LEFT JOIN usuario u
                       ON u.id_usuario = ca.id_usuario
                WHERE c.estado_validacion = CAST('pendiente' AS estado_aprobacion_enum)
                ORDER BY c.id_cooperativa ASC
                """)
                .query((rs, rowNum) -> new CooperativaAdminResponse(
                        rs.getInt("id_cooperativa"),
                        rs.getString("codigo_registro_oficial"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("rfc"),
                        rs.getString("estado_validacion"),
                        rs.getObject("id_usuario_admin", Integer.class),
                        rs.getString("nombre_admin"),
                        rs.getString("correo_admin")
                ))
                .list();
    }

    // Dictamina una cooperativa ('verificada' o 'rechazada') respetando el trigger de coop_admin
    @Transactional
    public CooperativaAdminResponse validarCooperativaYAdmin(
            Integer idCooperativa,
            ValidarCoopAdminRequest req
    ) {
        String estadoNormalizado = req.nuevoEstado().trim().toLowerCase(Locale.ROOT);
        if (!estadoNormalizado.equals("verificada") && !estadoNormalizado.equals("rechazada")) {
            throw new IllegalArgumentException("El estado debe ser 'verificada' o 'rechazada'.");
        }

        if ("rechazada".equals(estadoNormalizado)) {
            // Primero revocar/eliminar directivos pendientes antes de marcar la cooperativa como rechazada
            jdbcClient.sql("DELETE FROM coop_admin WHERE id_cooperativa = :idCoop")
                    .param("idCoop", idCooperativa)
                    .update();

            if (req.idUsuarioAdmin() != null) {
                jdbcClient.sql("DELETE FROM coop_admin WHERE id_usuario = :idUsuario")
                        .param("idUsuario", req.idUsuarioAdmin())
                        .update();
            }

            int filas = jdbcClient.sql("""
                    UPDATE cooperativa
                    SET estado_validacion = CAST('rechazada' AS estado_aprobacion_enum)
                    WHERE id_cooperativa = :idCoop
                    """)
                    .param("idCoop", idCooperativa)
                    .update();

            if (filas == 0) {
                throw new IllegalArgumentException("La cooperativa especificada no existe.");
            }
        } else {
            // Al validar: primero activar estado 'verificada' para que el trigger de coop_admin permita la asignación
            String nombreCooperativa = jdbcClient.sql("""
                    UPDATE cooperativa
                    SET estado_validacion = CAST('verificada' AS estado_aprobacion_enum)
                    WHERE id_cooperativa = :idCoop
                    RETURNING nombre_cooperativa
                    """)
                    .param("idCoop", idCooperativa)
                    .query(String.class)
                    .optional()
                    .orElseThrow(() -> new IllegalArgumentException("La cooperativa especificada no existe."));

            if (req.idUsuarioAdmin() != null) {
                boolean usuarioExiste = jdbcClient.sql("SELECT COUNT(*) FROM usuario WHERE id_usuario = :id")
                        .param("id", req.idUsuarioAdmin())
                        .query(Long.class)
                        .single() > 0;

                if (!usuarioExiste) {
                    throw new IllegalArgumentException("El usuario designado como COOP_ADMIN no existe.");
                }

                int actualizados = jdbcClient.sql("""
                        UPDATE coop_admin
                        SET id_cooperativa = :idCoop,
                            estado_facultad_admin = TRUE
                        WHERE id_usuario = :idUsuario
                        """)
                        .param("idCoop", idCooperativa)
                        .param("idUsuario", req.idUsuarioAdmin())
                        .update();

                if (actualizados == 0) {
                    jdbcClient.sql("""
                            INSERT INTO coop_admin (id_usuario, id_cooperativa, estado_facultad_admin)
                            VALUES (:idUsuario, :idCoop, TRUE)
                            """)
                            .param("idUsuario", req.idUsuarioAdmin())
                            .param("idCoop", idCooperativa)
                            .update();
                }
            } else {
                // Si ya existía un directivo en estado pendiente para esta cooperativa, habilitar su facultad
                jdbcClient.sql("""
                        UPDATE coop_admin
                        SET estado_facultad_admin = TRUE
                        WHERE id_cooperativa = :idCoop
                        """)
                        .param("idCoop", idCooperativa)
                        .update();
            }

            // Proyectar nodo ancla (:Cooperativa) en Neo4j
            try (var session = neo4jDriver.session()) {
                session.run("""
                        MERGE (c:Cooperativa {id_cooperativa: $idCoop})
                        SET c.nombre = $nombreCoop,
                            c.verificada = true
                        """, Values.parameters(
                        "idCoop", idCooperativa,
                        "nombreCoop", nombreCooperativa
                ));
            } catch (Exception ex) {
                log.warn("No se pudo sincronizar cooperativa verificada en Neo4j: {}", ex.getMessage());
            }
        }

        return jdbcClient.sql("""
                SELECT
                    c.id_cooperativa,
                    c.codigo_registro_oficial,
                    c.nombre_cooperativa,
                    c.rfc,
                    c.estado_validacion::text AS estado_validacion,
                    ca.id_usuario AS id_usuario_admin,
                    NULLIF(CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno), '') AS nombre_admin,
                    u.correo_electronico AS correo_admin
                FROM cooperativa c
                LEFT JOIN coop_admin ca ON ca.id_cooperativa = c.id_cooperativa
                LEFT JOIN usuario u ON u.id_usuario = ca.id_usuario
                WHERE c.id_cooperativa = :idCoop
                LIMIT 1
                """)
                .param("idCoop", idCooperativa)
                .query((rs, rowNum) -> new CooperativaAdminResponse(
                        rs.getInt("id_cooperativa"),
                        rs.getString("codigo_registro_oficial"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("rfc"),
                        rs.getString("estado_validacion"),
                        rs.getObject("id_usuario_admin", Integer.class),
                        rs.getString("nombre_admin"),
                        rs.getString("correo_admin")
                ))
                .single();
    }

    // Obtiene la ficha general del productor (identidad, afiliación y productos autorizados)
    @Transactional(readOnly = true)
    public PerfilProductorResumenResponse obtenerResumenPerfilProductor(Integer idUsuario) {
        List<ProductoPerfilResponse> productos = listarProductosDePerfil(idUsuario);

        return jdbcClient.sql("""
                SELECT
                    u.id_usuario,
                    CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno) AS nombre_completo,
                    u.correo_electronico,
                    pr.es_independiente,
                    pr.trust_score,
                    c.id_cooperativa,
                    c.nombre_cooperativa,
                    c.codigo_registro_oficial
                FROM usuario u
                JOIN producer pr ON pr.id_usuario = u.id_usuario
                LEFT JOIN membresia_cooperativa m
                       ON m.id_usuario = u.id_usuario
                      AND m.estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                LEFT JOIN cooperativa c
                       ON c.id_cooperativa = m.id_cooperativa
                WHERE u.id_usuario = :idUsuario
                LIMIT 1
                """)
                .param("idUsuario", idUsuario)
                .query((rs, rowNum) -> new PerfilProductorResumenResponse(
                        rs.getInt("id_usuario"),
                        rs.getString("nombre_completo"),
                        rs.getString("correo_electronico"),
                        rs.getBoolean("es_independiente"),
                        rs.getBigDecimal("trust_score"),
                        rs.getObject("id_cooperativa", Integer.class),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("codigo_registro_oficial"),
                        productos
                ))
                .optional()
                .orElseThrow(() -> new IllegalStateException("El usuario no cuenta con perfil de productor."));
    }

    // Lista los socios con membresía verificada en la cooperativa del COOP_ADMIN
    @Transactional(readOnly = true)
    public List<MembresiaResponse> listarMiembrosCooperativa(Integer idCoopAdmin) {
        Integer idCooperativa = obtenerCooperativaDeAdmin(idCoopAdmin);

        return jdbcClient.sql("""
                SELECT
                    m.id_membresia,
                    m.id_usuario,
                    CONCAT_WS(' ', (u.nombre_usuario).nombre, (u.nombre_usuario).apellido_paterno, (u.nombre_usuario).apellido_materno) AS nombre_productor,
                    m.id_cooperativa,
                    c.nombre_cooperativa,
                    m.estado_solicitud::text AS estado_solicitud,
                    m.fecha_solicitud,
                    m.fecha_resolucion
                FROM membresia_cooperativa m
                JOIN usuario u ON u.id_usuario = m.id_usuario
                JOIN cooperativa c ON c.id_cooperativa = m.id_cooperativa
                WHERE m.id_cooperativa = :idCoop
                  AND m.estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                ORDER BY nombre_productor ASC
                """)
                .param("idCoop", idCooperativa)
                .query((rs, rowNum) -> new MembresiaResponse(
                        rs.getInt("id_membresia"),
                        rs.getInt("id_usuario"),
                        rs.getString("nombre_productor"),
                        rs.getInt("id_cooperativa"),
                        rs.getString("nombre_cooperativa"),
                        rs.getString("estado_solicitud"),
                        rs.getObject("fecha_solicitud", OffsetDateTime.class),
                        rs.getObject("fecha_resolucion", OffsetDateTime.class)
                ))
                .list();
    }

    // Desafilia a un miembro verificado, restablece su independencia y remueve [:AFILIADO_A] en Neo4j
    @Transactional
    public void desafiliarMiembroCooperativa(Integer idCoopAdmin, Integer idMembresia) {
        Integer idCooperativaAdmin = obtenerCooperativaDeAdmin(idCoopAdmin);

        Integer idUsuarioMiembro = jdbcClient.sql("""
                SELECT id_usuario
                FROM membresia_cooperativa
                WHERE id_membresia = :idMembresia
                  AND id_cooperativa = :idCoop
                  AND estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                """)
                .param("idMembresia", idMembresia)
                .param("idCoop", idCooperativaAdmin)
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("La membresía no existe, no está activa o pertenece a otra cooperativa."));

        // Evita violar fun_coop_admin_validar_facultad() dejando un directivo activo sin membresía
        Long esDirectivoActivo = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM coop_admin
                WHERE id_usuario = :idUsuario
                  AND id_cooperativa = :idCoop
                  AND estado_facultad_admin = TRUE
                """)
                .param("idUsuario", idUsuarioMiembro)
                .param("idCoop", idCooperativaAdmin)
                .query(Long.class)
                .single();

        if (esDirectivoActivo > 0) {
            throw new IllegalStateException("No puedes desafiliar a un directivo activo de la cooperativa; primero revoca su facultad desde SYS_ADMIN.");
        }

        jdbcClient.sql("""
                DELETE FROM membresia_cooperativa
                WHERE id_membresia = :idMembresia
                  AND id_cooperativa = :idCoop
                """)
                .param("idMembresia", idMembresia)
                .param("idCoop", idCooperativaAdmin)
                .update();

        jdbcClient.sql("""
                UPDATE producer
                SET es_independiente = TRUE
                WHERE id_usuario = :idUsuario
                  AND NOT EXISTS (
                      SELECT 1
                      FROM membresia_cooperativa
                      WHERE id_usuario = :idUsuario
                        AND estado_solicitud = CAST('verificada' AS estado_aprobacion_enum)
                  )
                """)
                .param("idUsuario", idUsuarioMiembro)
                .update();

        try (var session = neo4jDriver.session()) {
            session.run("""
                    MATCH (p:Productor {id_usuario: $idUsuario})-[r:AFILIADO_A]->(c:Cooperativa {id_cooperativa: $idCoop})
                    DELETE r
                    WITH p
                    OPTIONAL MATCH (p)-[:AFILIADO_A]->(otra:Cooperativa)
                    WITH p, count(otra) AS totalCoops
                    SET p.es_independiente = (totalCoops = 0)
                    """, Values.parameters(
                    "idUsuario", idUsuarioMiembro,
                    "idCoop", idCooperativaAdmin
            ));
        } catch (Exception ex) {
            log.warn("No se pudo eliminar relación AFILIADO_A en Neo4j: {}", ex.getMessage());
        }
    }
}