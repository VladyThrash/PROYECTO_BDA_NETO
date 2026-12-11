package com.example.neto_android.data.model

// CONTRATOS DE PERFIL PRODUCTIVO
// Solo incluye los DTOs de lectura necesarios para consultar productos
// autorizados y la ficha del productor (se excluye gestión de cooperativas).

/**
 * Representa un producto que el productor tiene autorizado publicar en el mercado.
 * Se obtiene desde GET /api/productores/productos o dentro de PerfilProductorResumenResponse.
 */
data class ProductoPerfilResponse(
    val idUsuario: Int?,
    val idProducto: Int,
    val nombreProducto: String,
    val unidadMedida: String,               // Ej. "kg", "caja", "tonelada"
    val capacidadMaximaJornada: Double?,
    val fechaAlta: String?                  // Fecha en formato ISO-8601 enviada por Jackson
)

/**
 * Ficha integral de solo lectura para la pestaña "Perfil".
 * Se consume desde GET /api/productor/perfil.
 */
data class PerfilProductorResumenResponse(
    val idUsuario: Int,
    val nombreCompleto: String,
    val correoElectronico: String,
    val esIndependiente: Boolean,
    val trustScore: Double,
    val idCooperativa: Int?,
    val nombreCooperativa: String?,         // Nombre de la cooperativa si está afiliado; null si es independiente
    val codigoRegistroCooperativa: String?,
    val productos: List<ProductoPerfilResponse> // Lista de especialidades productivas habilitadas
)