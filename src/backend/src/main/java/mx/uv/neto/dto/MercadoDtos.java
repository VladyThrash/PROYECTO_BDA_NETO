package mx.uv.neto.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

// CONTRATOS DE ENTRADA Y SALIDA PARA CATÁLOGOS, LOTES, OFERTAS Y REPORTES
public final class MercadoDtos {

    private MercadoDtos() {
    }

    // Catálogo de productos agropecuarios y pesqueros
    public record CatalogoProductoResponse(
            Integer idProducto,
            Integer idCategoria,
            String nombreCategoria,
            String nombreProducto,
            String productoBase,
            String unidadMedida,
            Integer vidaUtilHoras
    ) {
    }

    // Catálogo de regiones productoras con centroide geográfico
    public record CatalogoRegionResponse(
            Integer idRegion,
            String nombreRegion,
            String municipio,
            String estado,
            BigDecimal latitud,
            BigDecimal longitud
    ) {
    }

    // Solicitud para publicar un lote nuevo en el mercado
    public record CrearLoteRequest(
            @NotNull(message = "El identificador del producto es obligatorio")
            Integer idProducto,

            @NotNull(message = "El identificador de la región es obligatorio")
            Integer idRegion,

            @NotNull(message = "La cantidad inicial es obligatoria")
            @DecimalMin(value = "0.01", message = "La cantidad inicial debe ser mayor a cero")
            BigDecimal cantidadInicial,

            @NotNull(message = "La fecha y hora de cosecha o captura es obligatoria")
            @PastOrPresent(message = "La fecha de cosecha o captura no puede ser futura")
            OffsetDateTime fechaCosechaCaptura
    ) {
    }

    // Banda cuantílica generada por el modelo de Machine Learning
    public record EstimacionMercadoDto(
            Integer idEstimacion,
            BigDecimal p25,
            BigDecimal p50,
            BigDecimal p75,
            String tendencia,
            BigDecimal variacionPorcentual,
            String nivelDemandaRelativa,
            OffsetDateTime fechaCalculo
    ) {
    }

    // Respuesta consolidada del lote publicado junto con su banda de precios
    public record LoteResponse(
            Integer idLote,
            Integer idUsuario,
            Integer idProducto,
            String nombreProducto,
            String unidadMedida,
            Integer idRegion,
            String nombreRegion,
            BigDecimal cantidadInicial,
            BigDecimal cantidadRemanente,
            OffsetDateTime fechaCosechaCaptura,
            OffsetDateTime fechaPublicacion,
            String estadoLote,
            EstimacionMercadoDto estimacion
    ) {
    }

    // Proyección de oferta activa desde vw_ofertas_activas con distancia PostGIS
    public record OfertaActivaResponse(
            Integer idLote,
            Integer idUsuario,
            String productor,
            BigDecimal trustScore,
            Boolean esIndependiente,
            Integer idProducto,
            String nombreProducto,
            String productoBase,
            String nombreCategoria,
            String unidadMedida,
            Integer idRegion,
            String nombreRegion,
            String municipio,
            String estado,
            BigDecimal latitud,
            BigDecimal longitud,
            Double distanciaKm,
            BigDecimal cantidadInicial,
            BigDecimal cantidadRemanente,
            OffsetDateTime fechaCosechaCaptura,
            OffsetDateTime fechaPublicacion,
            BigDecimal precioP25,
            BigDecimal precioP50,
            BigDecimal precioP75,
            String tendencia,
            BigDecimal variacionPorcentual,
            String nivelDemandaRelativa,
            OffsetDateTime fechaEstimacion
    ) {
    }

    // Solicitud para reportar una transacción de cierre sobre un lote
    public record RegistrarReporteRequest(
            @NotNull(message = "El identificador del lote es obligatorio")
            Integer idLote,

            @NotNull(message = "El precio unitario de cierre es obligatorio")
            @DecimalMin(value = "0.01", message = "El precio unitario debe ser mayor a cero")
            BigDecimal precioUnitarioCierre,

            @NotNull(message = "La cantidad vendida es obligatoria")
            @DecimalMin(value = "0.01", message = "La cantidad vendida debe ser mayor a cero")
            BigDecimal cantidadVendida,

            OffsetDateTime fechaCierre
    ) {
    }

    // Resultado de auditoría automática devuelto por los triggers de PostgreSQL
    public record ReportePrecioResponse(
            Integer idReporte,
            Integer idLote,
            BigDecimal precioUnitarioCierre,
            BigDecimal cantidadVendida,
            OffsetDateTime fechaCierre,
            BigDecimal tiempoAbsorcionHoras,
            String estadoValidacion,
            BigDecimal pesoConfianzaAplicado
    ) {
    }

    // Contratos internos de comunicación con el microservicio FastAPI (ml_service)
    public record MlPrediccionRequest(
            @JsonProperty("id_producto") Integer idProducto,
            @JsonProperty("id_region") Integer idRegion,
            @JsonProperty("cantidad_lote") Double cantidadLote,
            @JsonProperty("edad_producto_horas") Double edadProductoHoras
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MlPrediccionResponse(
            @JsonProperty("precio_estimado") MlBandaPrecio precioEstimado
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MlBandaPrecio(
            BigDecimal p25,
            BigDecimal p50,
            BigDecimal p75
    ) {
    }

    // Resumen estadístico de precios por producto y microrregión (vista para PRODUCER)
    public record ResumenMercadoRegionResponse(
            Integer idProducto,
            String nombreProducto,
            String unidadMedida,
            Integer idRegion,
            String nombreRegion,
            String municipio,
            Long totalLotesActivos,
            BigDecimal volumenTotalDisponible,
            BigDecimal promedioP25,
            BigDecimal promedioP50,
            BigDecimal promedioP75,
            BigDecimal variacionPorcentualPromedio,
            String tendenciaDominante,
            BigDecimal trustScorePromedio
    ) {
    }
}