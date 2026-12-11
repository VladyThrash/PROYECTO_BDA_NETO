package com.example.neto_android.data.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Interceptor de OkHttp que se ejecuta automáticamente antes de enviar cada petición HTTP.
 * Si hay una sesión iniciada, agrega la cabecera "Authorization: Bearer <token>"
 * sin tener que pasar el token manualmente en cada llamada de Retrofit.
 */
class AuthInterceptor(
    private val sessionManager: SessionManager
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val token = sessionManager.obtenerToken()

        if (token.isNullOrBlank()) {
            return chain.proceed(originalRequest)
        }

        val authenticatedRequest = originalRequest.newBuilder()
            .header("Authorization", "Bearer $token")
            .build()

        return chain.proceed(authenticatedRequest)
    }
}