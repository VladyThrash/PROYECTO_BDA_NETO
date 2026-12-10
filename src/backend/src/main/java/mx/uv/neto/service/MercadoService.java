package mx.uv.neto.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.uv.neto.dto.MercadoDtos.CatalogoProductoResponse;
import mx.uv.neto.dto.MercadoDtos.CatalogoRegionResponse;
import mx.uv.neto.dto.MercadoDtos.CrearLoteRequest;
import mx.uv.neto.dto.MercadoDtos.EstimacionMercadoDto;
import mx.uv.neto.dto.MercadoDtos.LoteResponse;
import mx.uv.neto.dto.MercadoDtos.MlBandaPrecio;
import mx.uv.neto.dto.MercadoDtos.MlPrediccionRequest;
import mx.uv.neto.dto.MercadoDtos.MlPrediccionResponse;
import mx.uv.neto.dto.MercadoDtos.OfertaActivaResponse;
import mx.uv.neto.dto.MercadoDtos.RegistrarReporteRequest;
import mx.uv.neto.dto.MercadoDtos.ReportePrecioResponse;
import mx.uv.neto.dto.MercadoDtos.ResumenMercadoRegionResponse;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

// ORQUESTACIÓN COMERCIAL: LOTES, INFERENCIA ML, POSTGIS Y VALIDACIÓN DE CIERRES
@Slf4j
@Service
@RequiredArgsConstructor
public class MercadoService {

    private final JdbcClient jdbcClient;
    private final RestClient mlRestClient;

    // Consulta los productos activos junto con su categoría y unidad de medida
    @Transactional(readOnly = true)
    public List<CatalogoProductoResponse> listarProductosActivos() {
        return jdbcClient.sql("""
                SELECT
                    p.id_producto,
                    p.id_categoria,
                    c.nombre_categoria,
                    p.nombre_producto,
                    p.producto_base,
                    p.unidad_medida::text AS unidad_medida,
                    p.vida_util_horas
                FROM producto p
                JOIN categoria_producto c ON c.id_categoria = p.id_categoria
                WHERE p.activo = TRUE
                ORDER BY c.nombre_categoria, p.nombre_producto
                """)
                .query((rs, rowNum) -> new CatalogoProductoResponse(
                        rs.getInt("id_producto"),
                        rs.getInt("id_categoria"),
                        rs.getString("nombre_categoria"),
                        rs.getString("nombre_producto"),
                        rs.getString("producto_base"),
                        rs.getString("unidad_medida"),
                        rs.getInt("vida_util_horas")
                ))
                .list();
    }

    // Consulta las regiones geográficas descomponiendo el tipo compuesto centroide
    @Transactional(readOnly = true)
    public List<CatalogoRegionResponse> listarRegiones() {
        return jdbcClient.sql("""
                SELECT
                    id_region,
                    nombre_region,
                    municipio,
                    estado,
                    (centroide).latitud AS latitud,
                    (centroide).longitud AS longitud
                FROM region
                ORDER BY estado, municipio, nombre_region
                """)
                .query((rs, rowNum) -> new CatalogoRegionResponse(
                        rs.getInt("id_region"),
                        rs.getString("nombre_region"),
                        rs.getString("municipio"),
                        rs.getString("estado"),
                        rs.getBigDecimal("latitud"),
                        rs.getBigDecimal("longitud")
                ))
                .list();
    }

    // Publica un lote nuevo y persiste su banda cuantílica obtenida desde ml_service
    @Transactional
    public LoteResponse publicarLote(Integer idUsuario, CrearLoteRequest req) {
        boolean esProductor = jdbcClient.sql("SELECT COUNT(*) FROM producer WHERE id_usuario = :id")
                .param("id", idUsuario)
                .query(Long.class)
                .single() > 0;

        if (!esProductor) {
            throw new IllegalStateException("Solo los usuarios con perfil de productor pueden publicar lotes.");
        }

        // Insertar lote (trg_lote_validar_insercion valida vigencia y cantidades)
        LoteInsertadoRow lote = jdbcClient.sql("""
                INSERT INTO lote (
                    id_usuario,
                    id_region,
                    id_producto,
                    cantidad_inicial,
                    cantidad_remanente,
                    fecha_cosecha_captura
                )
                VALUES (
                    :idUsuario,
                    :idRegion,
                    :idProducto,
                    :cantidad,
                    :cantidad,
                    :fechaCosecha
                )
                RETURNING
                    id_lote,
                    fecha_cosecha_captura,
                    fecha_publicacion,
                    estado_lote::text AS estado_lote
                """)
                .param("idUsuario", idUsuario)
                .param("idRegion", req.idRegion())
                .param("idProducto", req.idProducto())
                .param("cantidad", req.cantidadInicial())
                .param("fechaCosecha", req.fechaCosechaCaptura())
                .query((rs, rowNum) -> new LoteInsertadoRow(
                        rs.getInt("id_lote"),
                        rs.getObject("fecha_cosecha_captura", OffsetDateTime.class),
                        rs.getObject("fecha_publicacion", OffsetDateTime.class),
                        rs.getString("estado_lote")
                ))
                .single();

        // Calcular antigüedad del producto en horas y consultar el modelo cuantílico
        double edadHoras = Math.max(0.0,
                Duration.between(lote.fechaCosechaCaptura(), lote.fechaPublicacion()).toMinutes() / 60.0);

        MlBandaPrecio banda = solicitarEstimacionMl(
                req.idProducto(),
                req.idRegion(),
                req.cantidadInicial().doubleValue(),
                edadHoras
        );

        // Calcular indicadores relativos contra el histórico reciente del producto/región
        IndicadoresMercado indicadores = calcularIndicadoresMercado(
                req.idProducto(),
                req.idRegion(),
                banda.p50()
        );

        // Guardar estimación usando el tipo compuesto precio_estimado_type y ENUMs nativos
        EstimacionMercadoDto estimacion = jdbcClient.sql("""
                INSERT INTO estimacion_mercado (
                    id_lote,
                    precio_estimado,
                    tendencia,
                    variacion_porcentual,
                    nivel_demanda_relativa
                )
                VALUES (
                    :idLote,
                    ROW(:p25, :p50, :p75)::precio_estimado_type,
                    CAST(:tendencia AS tendencia_enum),
                    :variacion,
                    CAST(:demanda AS nivel_demanda_enum)
                )
                RETURNING
                    id_estimacion,
                    (precio_estimado).p25 AS p25,
                    (precio_estimado).p50 AS p50,
                    (precio_estimado).p75 AS p75,
                    tendencia::text AS tendencia,
                    variacion_porcentual,
                    nivel_demanda_relativa::text AS nivel_demanda_relativa,
                    fecha_hora_calculo
                """)
                .param("idLote", lote.idLote())
                .param("p25", banda.p25())
                .param("p50", banda.p50())
                .param("p75", banda.p75())
                .param("tendencia", indicadores.tendencia())
                .param("variacion", indicadores.variacionPorcentual())
                .param("demanda", indicadores.nivelDemandaRelativa())
                .query((rs, rowNum) -> new EstimacionMercadoDto(
                        rs.getInt("id_estimacion"),
                        rs.getBigDecimal("p25"),
                        rs.getBigDecimal("p50"),
                        rs.getBigDecimal("p75"),
                        rs.getString("tendencia"),
                        rs.getBigDecimal("variacion_porcentual"),
                        rs.getString("nivel_demanda_relativa"),
                        rs.getObject("fecha_hora_calculo", OffsetDateTime.class)
                ))
                .single();

        // Recuperar nombres de catálogo para devolver la ficha completa del lote
        MetaCatalogoRow meta = jdbcClient.sql("""
                SELECT
                    p.nombre_producto,
                    p.unidad_medida::text AS unidad_medida,
                    r.nombre_region
                FROM producto p, region r
                WHERE p.id_producto = :idProducto AND r.id_region = :idRegion
                """)
                .param("idProducto", req.idProducto())
                .param("idRegion", req.idRegion())
                .query((rs, rowNum) -> new MetaCatalogoRow(
                        rs.getString("nombre_producto"),
                        rs.getString("unidad_medida"),
                        rs.getString("nombre_region")
                ))
                .single();

        return new LoteResponse(
                lote.idLote(),
                idUsuario,
                req.idProducto(),
                meta.nombreProducto(),
                meta.unidadMedida(),
                req.idRegion(),
                meta.nombreRegion(),
                req.cantidadInicial(),
                req.cantidadInicial(),
                lote.fechaCosechaCaptura(),
                lote.fechaPublicacion(),
                lote.estadoLote(),
                estimacion
        );
    }

    // Lista los lotes propios del productor autenticado con su última estimación
    @Transactional(readOnly = true)
    public List<LoteResponse> listarLotesPorProductor(Integer idUsuario) {
        return jdbcClient.sql("""
                SELECT
                    l.id_lote,
                    l.id_usuario,
                    l.id_producto,
                    p.nombre_producto,
                    p.unidad_medida::text AS unidad_medida,
                    l.id_region,
                    r.nombre_region,
                    l.cantidad_inicial,
                    l.cantidad_remanente,
                    l.fecha_cosecha_captura,
                    l.fecha_publicacion,
                    l.estado_lote::text AS estado_lote,
                    em.id_estimacion,
                    (em.precio_estimado).p25 AS p25,
                    (em.precio_estimado).p50 AS p50,
                    (em.precio_estimado).p75 AS p75,
                    em.tendencia::text AS tendencia,
                    em.variacion_porcentual,
                    em.nivel_demanda_relativa::text AS nivel_demanda_relativa,
                    em.fecha_hora_calculo
                FROM lote l
                JOIN producto p ON p.id_producto = l.id_producto
                JOIN region r ON r.id_region = l.id_region
                LEFT JOIN LATERAL (
                    SELECT *
                    FROM estimacion_mercado
                    WHERE id_lote = l.id_lote
                    ORDER BY fecha_hora_calculo DESC
                    LIMIT 1
                ) em ON TRUE
                WHERE l.id_usuario = :idUsuario
                ORDER BY l.fecha_publicacion DESC
                """)
                .param("idUsuario", idUsuario)
                .query((rs, rowNum) -> {
                    Integer idEst = rs.getObject("id_estimacion", Integer.class);
                    EstimacionMercadoDto estDto = idEst == null ? null : new EstimacionMercadoDto(
                            idEst,
                            rs.getBigDecimal("p25"),
                            rs.getBigDecimal("p50"),
                            rs.getBigDecimal("p75"),
                            rs.getString("tendencia"),
                            rs.getBigDecimal("variacion_porcentual"),
                            rs.getString("nivel_demanda_relativa"),
                            rs.getObject("fecha_hora_calculo", OffsetDateTime.class)
                    );

                    return new LoteResponse(
                            rs.getInt("id_lote"),
                            rs.getInt("id_usuario"),
                            rs.getInt("id_producto"),
                            rs.getString("nombre_producto"),
                            rs.getString("unidad_medida"),
                            rs.getInt("id_region"),
                            rs.getString("nombre_region"),
                            rs.getBigDecimal("cantidad_inicial"),
                            rs.getBigDecimal("cantidad_remanente"),
                            rs.getObject("fecha_cosecha_captura", OffsetDateTime.class),
                            rs.getObject("fecha_publicacion", OffsetDateTime.class),
                            rs.getString("estado_lote"),
                            estDto
                    );
                })
                .list();
    }

    // Consulta ofertas activas con filtros de dominio y proximidad espacial PostGIS
    @Transactional(readOnly = true)
    public List<OfertaActivaResponse> buscarOfertasActivas(
            Integer idProducto,
            Integer idRegion,
            Double latitud,
            Double longitud,
            Double radioKm,
            BigDecimal minTrustScore,
            int limite
    ) {
        if (radioKm != null && (latitud == null || longitud == null)) {
            throw new IllegalArgumentException("Para filtrar por radioKm debes proporcionar lat y lon.");
        }

        int limiteSeguro = Math.min(Math.max(limite, 1), 200);
        Double radioMetros = radioKm != null ? radioKm * 1000.0 : null;

        // Combina vw_ofertas_activas con el polígono PostGIS (SRID 4326) de cada región
        return jdbcClient.sql("""
                SELECT
                    v.id_lote,
                    v.id_usuario,
                    v.productor,
                    v.trust_score,
                    v.es_independiente,
                    v.id_producto,
                    v.nombre_producto,
                    v.producto_base,
                    v.nombre_categoria,
                    v.unidad_medida::text AS unidad_medida,
                    v.id_region,
                    v.nombre_region,
                    v.municipio,
                    v.estado,
                    v.latitud,
                    v.longitud,
                    CASE
                        WHEN :lat IS NOT NULL AND :lon IS NOT NULL THEN
                            ROUND((ST_Distance(
                                r.poligono_geografico::geography,
                                ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography
                            ) / 1000.0)::numeric, 2)::double precision
                        ELSE NULL
                    END AS distancia_km,
                    v.cantidad_inicial,
                    v.cantidad_remanente,
                    v.fecha_cosecha_captura,
                    v.fecha_publicacion,
                    v.precio_p25,
                    v.precio_p50,
                    v.precio_p75,
                    v.tendencia::text AS tendencia,
                    v.variacion_porcentual,
                    v.nivel_demanda_relativa::text AS nivel_demanda_relativa,
                    v.fecha_estimacion
                FROM vw_ofertas_activas v
                JOIN region r ON r.id_region = v.id_region
                WHERE (:idProducto IS NULL OR v.id_producto = :idProducto)
                  AND (:idRegion IS NULL OR v.id_region = :idRegion)
                  AND (:minTrust IS NULL OR v.trust_score >= :minTrust)
                  AND (:radioMetros IS NULL OR ST_DWithin(
                        r.poligono_geografico::geography,
                        ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography,
                        :radioMetros
                  ))
                ORDER BY
                    CASE WHEN :lat IS NOT NULL AND :lon IS NOT NULL THEN
                        ST_Distance(
                            r.poligono_geografico::geography,
                            ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography
                        )
                    ELSE 0 END ASC,
                    v.trust_score DESC,
                    v.fecha_publicacion DESC
                LIMIT :limite
                """)
                .param("idProducto", idProducto, Types.INTEGER)
                .param("idRegion", idRegion, Types.INTEGER)
                .param("lat", latitud, Types.DOUBLE)
                .param("lon", longitud, Types.DOUBLE)
                .param("radioMetros", radioMetros, Types.DOUBLE)
                .param("minTrust", minTrustScore, Types.NUMERIC)
                .param("limite", limiteSeguro, Types.INTEGER)
                .query((rs, rowNum) -> new OfertaActivaResponse(
                        rs.getInt("id_lote"),
                        rs.getInt("id_usuario"),
                        rs.getString("productor"),
                        rs.getBigDecimal("trust_score"),
                        rs.getBoolean("es_independiente"),
                        rs.getInt("id_producto"),
                        rs.getString("nombre_producto"),
                        rs.getString("producto_base"),
                        rs.getString("nombre_categoria"),
                        rs.getString("unidad_medida"),
                        rs.getInt("id_region"),
                        rs.getString("nombre_region"),
                        rs.getString("municipio"),
                        rs.getString("estado"),
                        rs.getBigDecimal("latitud"),
                        rs.getBigDecimal("longitud"),
                        rs.getObject("distancia_km", Double.class),
                        rs.getBigDecimal("cantidad_inicial"),
                        rs.getBigDecimal("cantidad_remanente"),
                        rs.getObject("fecha_cosecha_captura", OffsetDateTime.class),
                        rs.getObject("fecha_publicacion", OffsetDateTime.class),
                        rs.getBigDecimal("precio_p25"),
                        rs.getBigDecimal("precio_p50"),
                        rs.getBigDecimal("precio_p75"),
                        rs.getString("tendencia"),
                        rs.getBigDecimal("variacion_porcentual"),
                        rs.getString("nivel_demanda_relativa"),
                        rs.getObject("fecha_estimacion", OffsetDateTime.class)
                ))
                .list();
    }

    // Registra un cierre de venta y retorna el veredicto del trigger de validación
    @Transactional
    public ReportePrecioResponse registrarReporteCierre(Integer idUsuario, RegistrarReporteRequest req) {
        Integer propietarioLote = jdbcClient.sql("SELECT id_usuario FROM lote WHERE id_lote = :idLote")
                .param("idLote", req.idLote())
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("El lote especificado no existe."));

        if (!propietarioLote.equals(idUsuario)) {
            throw new IllegalStateException("Solo el productor propietario del lote puede reportar cierres de venta.");
        }

        OffsetDateTime fechaCierreEfectiva = req.fechaCierre() != null ? req.fechaCierre() : OffsetDateTime.now();

        // Los triggers BEFORE/AFTER INSERT clasifican el reporte (aprobado/sombra/cuarentena),
        // calculan tiempo_absorcion_horas, fijan peso_confianza_aplicado y descuentan inventario.
        return jdbcClient.sql("""
                INSERT INTO reporte_precio (
                    id_lote,
                    precio_unitario_cierre,
                    cantidad_vendida,
                    fecha_cierre
                )
                VALUES (
                    :idLote,
                    :precioCierre,
                    :cantidadVendida,
                    :fechaCierre
                )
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
                .param("idLote", req.idLote())
                .param("precioCierre", req.precioUnitarioCierre())
                .param("cantidadVendida", req.cantidadVendida())
                .param("fechaCierre", fechaCierreEfectiva)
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
                .single();
    }

    // Invoca POST /predecir en el microservicio FastAPI para obtener p25, p50 y p75
    private MlBandaPrecio solicitarEstimacionMl(
            Integer idProducto,
            Integer idRegion,
            double cantidadLote,
            double edadHoras
    ) {
        MlPrediccionRequest payload = new MlPrediccionRequest(
                idProducto,
                idRegion,
                cantidadLote,
                edadHoras
        );

        MlPrediccionResponse respuesta = mlRestClient.post()
                .uri("/predecir")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(MlPrediccionResponse.class);

        if (respuesta == null || respuesta.precioEstimado() == null) {
            throw new IllegalStateException("El servicio de Machine Learning no devolvió una banda de precios válida.");
        }

        return respuesta.precioEstimado();
    }

    // Calcula tendencia, variación porcentual y demanda relativa frente al histórico
    private IndicadoresMercado calcularIndicadoresMercado(
            Integer idProducto,
            Integer idRegion,
            BigDecimal p50Actual
    ) {
        BigDecimal promedioHistorico = jdbcClient.sql("""
                SELECT AVG(r.precio_unitario_cierre)
                FROM reporte_precio r
                JOIN lote l ON l.id_lote = r.id_lote
                WHERE l.id_producto = :idProducto
                  AND l.id_region = :idRegion
                  AND r.estado_validacion = CAST('aprobado' AS estado_validacion_reporte_enum)
                  AND r.fecha_cierre >= NOW() - INTERVAL '30 days'
                """)
                .param("idProducto", idProducto)
                .param("idRegion", idRegion)
                .query(BigDecimal.class)
                .optional()
                .orElse(null);

        BigDecimal variacion = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        String tendencia = "estable";

        if (promedioHistorico != null && promedioHistorico.compareTo(BigDecimal.ZERO) > 0) {
            variacion = p50Actual.subtract(promedioHistorico)
                    .divide(promedioHistorico, 4, RoundingMode.HALF_UP)
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP);

            if (variacion.compareTo(BigDecimal.valueOf(3.0)) > 0) {
                tendencia = "alza";
            } else if (variacion.compareTo(BigDecimal.valueOf(-3.0)) < 0) {
                tendencia = "baja";
            }
        }

        Long lotesActivos = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM lote
                WHERE id_producto = :idProducto
                  AND id_region = :idRegion
                  AND estado_lote = CAST('disponible' AS estado_lote_enum)
                """)
                .param("idProducto", idProducto)
                .param("idRegion", idRegion)
                .query(Long.class)
                .single();

        String demanda = lotesActivos <= 5 ? "alta" : (lotesActivos <= 20 ? "equilibrada" : "baja");
        return new IndicadoresMercado(tendencia, variacion, demanda);
    }

    private record LoteInsertadoRow(
            Integer idLote,
            OffsetDateTime fechaCosechaCaptura,
            OffsetDateTime fechaPublicacion,
            String estadoLote
    ) {
    }

    private record MetaCatalogoRow(
            String nombreProducto,
            String unidadMedida,
            String nombreRegion
    ) {
    }

    private record IndicadoresMercado(
            String tendencia,
            BigDecimal variacionPorcentual,
            String nivelDemandaRelativa
    ) {
    }

    // Agrega precios promedio (P25, P50, P75) y tendencia dominante por producto y microrregión
    @Transactional(readOnly = true)
    public List<ResumenMercadoRegionResponse> obtenerResumenPorProductoYRegion(
            Integer idProducto,
            Integer idRegion,
            BigDecimal minTrustScore
    ) {
        return jdbcClient.sql("""
                SELECT
                    v.id_producto,
                    v.nombre_producto,
                    v.unidad_medida::text AS unidad_medida,
                    v.id_region,
                    v.nombre_region,
                    v.municipio,
                    COUNT(v.id_lote) AS total_lotes_activos,
                    ROUND(COALESCE(SUM(v.cantidad_remanente), 0), 2) AS volumen_total_disponible,
                    ROUND(AVG(v.precio_p25), 2) AS promedio_p25,
                    ROUND(AVG(v.precio_p50), 2) AS promedio_p50,
                    ROUND(AVG(v.precio_p75), 2) AS promedio_p75,
                    ROUND(COALESCE(AVG(v.variacion_porcentual), 0), 2) AS variacion_porcentual_promedio,
                    COALESCE(MODE() WITHIN GROUP (ORDER BY v.tendencia::text), 'estable') AS tendencia_dominante,
                    ROUND(COALESCE(AVG(v.trust_score), 0), 4) AS trust_score_promedio
                FROM vw_ofertas_activas v
                WHERE (:idProducto IS NULL OR v.id_producto = :idProducto)
                  AND (:idRegion IS NULL OR v.id_region = :idRegion)
                  AND (:minTrust IS NULL OR v.trust_score >= :minTrust)
                GROUP BY
                    v.id_producto,
                    v.nombre_producto,
                    v.unidad_medida,
                    v.id_region,
                    v.nombre_region,
                    v.municipio
                ORDER BY v.nombre_producto ASC, v.nombre_region ASC
                """)
                .param("idProducto", idProducto, Types.INTEGER)
                .param("idRegion", idRegion, Types.INTEGER)
                .param("minTrust", minTrustScore, Types.NUMERIC)
                .query((rs, rowNum) -> new ResumenMercadoRegionResponse(
                        rs.getInt("id_producto"),
                        rs.getString("nombre_producto"),
                        rs.getString("unidad_medida"),
                        rs.getInt("id_region"),
                        rs.getString("nombre_region"),
                        rs.getString("municipio"),
                        rs.getLong("total_lotes_activos"),
                        rs.getBigDecimal("volumen_total_disponible"),
                        rs.getBigDecimal("promedio_p25"),
                        rs.getBigDecimal("promedio_p50"),
                        rs.getBigDecimal("promedio_p75"),
                        rs.getBigDecimal("variacion_porcentual_promedio"),
                        rs.getString("tendencia_dominante"),
                        rs.getBigDecimal("trust_score_promedio")
                ))
                .list();
    }
}