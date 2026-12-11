package com.example.neto_android.data.network

import com.example.neto_android.data.model.*
import retrofit2.Response
import retrofit2.http.*

/**
 * Define todos los endpoints REST del backend Spring Boot que consumirá la app móvil.
 * Todas las funciones son 'suspend' para ejecutarse de forma asíncrona con corrutinas de Kotlin
 * sin bloquear el hilo principal (UI Thread) de Android.
 */
interface NetoApiService {

    // --- Autenticación y perfil de sesión ---
    @POST("api/auth/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @GET("api/auth/me")
    suspend fun obtenerMiUsuario(): Response<PerfilUsuarioResponse>

    // --- Catálogos públicos (no requieren token) ---
    @GET("api/catalogos/productos")
    suspend fun listarProductos(): Response<List<CatalogoProductoResponse>>

    @GET("api/catalogos/regiones")
    suspend fun listarRegiones(): Response<List<CatalogoRegionResponse>>

    // --- Módulo Mercado (resumen agregado por plaza y filtro de confianza) ---
    @GET("api/ofertas/resumen")
    suspend fun obtenerResumenMercado(
        @Query("idProducto") idProducto: Int? = null,
        @Query("idRegion") idRegion: Int? = null,
        @Query("trustMinimo") trustMinimo: Double? = null
    ): Response<List<ResumenMercadoRegionResponse>>

    // --- Módulo Perfil y productos habilitados del productor ---
    @GET("api/productores/productos")
    suspend fun listarMisProductosAutorizados(): Response<List<ProductoPerfilResponse>>

    @GET("api/productor/perfil")
    suspend fun obtenerPerfilProductor(): Response<PerfilProductorResumenResponse>

    // --- Módulo Mi Producción (lotes propios y registro de cierres de venta) ---
    @GET("api/lotes/mios")
    suspend fun listarMisLotes(): Response<List<LoteResponse>>

    @POST("api/lotes")
    suspend fun crearLote(@Body request: CrearLoteRequest): Response<LoteResponse>

    @POST("api/reportes")
    suspend fun registrarReporte(@Body request: RegistrarReporteRequest): Response<ReportePrecioResponse>
}