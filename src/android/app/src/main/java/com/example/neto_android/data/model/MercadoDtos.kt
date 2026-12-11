package com.example.neto_android.data.model

// CONTRATOS DE CATÁLOGOS, MERCADO, LOTES Y CIERRES DE VENTA
// Equivalentes en Kotlin de MercadoDtos.java.

/**
 * Elemento del catálogo maestro de productos (GET /api/catalogos/productos).
 * Sobrescribe toString() para que los selectores (Spinner / AutoCompleteTextView)
 * muestren directamente "Nombre (unidad)" sin adaptadores complejos.
 */
data class CatalogoProductoResponse(
    val idProducto: Int,
    val idCategoria: Int?,
    val nombreCategoria: String?,
    val nombreProducto: String,
    val productoBase: String?,
    val unidadMedida: String,
    val vidaUtilHoras: Int?
) {
    override fun toString(): String = "$nombreProducto ($unidadMedida)"
}

/**
 * Elemento del catálogo de microrregiones productoras (GET /api/catalogos/regiones).
 * Sobrescribe toString() para mostrarse directamente en los menús desplegables de filtro.
 */
data class CatalogoRegionResponse(
    val idRegion: Int,
    val nombreRegion: String,
    val municipio: String?,
    val estado: String?,
    val latitud: Double?,
    val longitud: Double?
) {
    override fun toString(): String = nombreRegion
}

/**
 * Petición enviada a POST /api/lotes para publicar un nuevo lote en "Mi Producción".
 */
data class CrearLoteRequest(
    val idProducto: Int,
    val idRegion: Int,
    val cantidadInicial: Double,
    val fechaCosechaCaptura: String      // Cadena ISO-8601 con zona horaria (ej. "2026-12-10T08:30:00-06:00")
)

/**
 * Banda cuantílica de precios calculada por el microservicio FastAPI al crear un lote.
 */
data class EstimacionMercadoDto(
    val idEstimacion: Int?,
    val p25: Double?,                   // Percentil 25 (piso competitivo)
    val p50: Double?,                   // Percentil 50 (mediana de referencia justa)
    val p75: Double?,                   // Percentil 75 (techo superior)
    val tendencia: String?,             // Ej. "ALZA", "ESTABLE", "BAJA"
    val variacionPorcentual: Double?,
    val nivelDemandaRelativa: String?,
    val fechaCalculo: String?
)

/**
 * Representa un lote publicado por el productor (GET /api/lotes/mios y respuesta de POST /api/lotes).
 */
data class LoteResponse(
    val idLote: Int,
    val idUsuario: Int,
    val idProducto: Int,
    val nombreProducto: String,
    val unidadMedida: String,
    val idRegion: Int,
    val nombreRegion: String,
    val cantidadInicial: Double,
    val cantidadRemanente: Double,      // Inventario que aún queda disponible por vender
    val fechaCosechaCaptura: String?,
    val fechaPublicacion: String?,
    val estadoLote: String,             // Ej. "activo", "agotado", "expirado"
    val estimacion: EstimacionMercadoDto?
)

/**
 * Petición enviada a POST /api/reportes para registrar el cierre de venta de un lote activo.
 */
data class RegistrarReporteRequest(
    val idLote: Int,
    val precioUnitarioCierre: Double,
    val cantidadVendida: Double,
    val fechaCierre: String? = null     // Si se envía null, el backend asigna la hora actual del servidor
)

/**
 * Respuesta devuelta por POST /api/reportes tras evaluar los triggers antifraude de PostgreSQL.
 */
data class ReportePrecioResponse(
    val idReporte: Int,
    val idLote: Int,
    val precioUnitarioCierre: Double,
    val cantidadVendida: Double,
    val fechaCierre: String?,
    val tiempoAbsorcionHoras: Double?,
    val estadoValidacion: String,       // "aprobado", "cuarentena" o "sombra"
    val pesoConfianzaAplicado: Double?
)

/**
 * Tarjeta agregada por producto y región para la pantalla "Mercado" (GET /api/ofertas/resumen).
 * Protege la privacidad mostrando promedios de plaza en lugar de productores individuales.
 */
data class ResumenMercadoRegionResponse(
    val idProducto: Int,
    val nombreProducto: String,
    val unidadMedida: String,
    val idRegion: Int,
    val nombreRegion: String,
    val municipio: String?,
    val totalLotesActivos: Long,
    val volumenTotalDisponible: Double,
    val promedioP25: Double?,
    val promedioP50: Double?,
    val promedioP75: Double?,
    val variacionPorcentualPromedio: Double?,
    val tendenciaDominante: String?,
    val trustScorePromedio: Double?
)