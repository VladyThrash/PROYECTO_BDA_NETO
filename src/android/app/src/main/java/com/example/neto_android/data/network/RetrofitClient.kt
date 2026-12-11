package com.example.neto_android.data.network

import android.content.Context
import com.example.neto_android.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Fábrica Singleton que construye y reutiliza una única instancia de Retrofit y OkHttp
 * durante todo el ciclo de vida de la aplicación.
 */
object RetrofitClient {

    @Volatile
    private var apiService: NetoApiService? = null

    /**
     * Devuelve la instancia lista de NetoApiService (la crea solo la primera vez que se llama).
     */
    fun getApi(context: Context): NetoApiService {
        return apiService ?: synchronized(this) {
            apiService ?: buildRetrofit(context.applicationContext).also { apiService = it }
        }
    }

    /**
     * Configura OkHttp (interceptor JWT, logs en Logcat y tiempos de espera) y conecta Gson.
     */
    private fun buildRetrofit(appContext: Context): NetoApiService {
        val sessionManager = SessionManager(appContext)

        // En modo DEBUG imprime en Logcat el JSON enviado y recibido para facilitar depuración
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BODY
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }

        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(sessionManager))
            .addInterceptor(AuthInterceptor(sessionManager))
            .addInterceptor(loggingInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(BuildConfig.BASE_URL) // URL definida en app/build.gradle.kts
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(NetoApiService::class.java)
    }

    /**
     * Extrae el mensaje legible ("message" o "error") del JSON de error que devuelve
     * GlobalExceptionHandler en Spring Boot cuando ocurre un HTTP 400, 401, 403 o 404.
     */
    fun extraerMensajeError(errorBody: ResponseBody?, fallback: String = "Error en la operación"): String {
        val raw = errorBody?.string() ?: return fallback
        return runCatching {
            val json = JSONObject(raw)
            json.optString("message").ifBlank {
                json.optString("error").ifBlank { fallback }
            }
        }.getOrDefault(fallback)
    }

    private class DynamicBaseUrlInterceptor(
        private val sessionManager: SessionManager
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val originalRequest = chain.request()
            val nuevaBase = sessionManager.obtenerBaseUrl().toHttpUrlOrNull()
                ?: return chain.proceed(originalRequest)

            val nuevaUrl = originalRequest.url.newBuilder()
                .scheme(nuevaBase.scheme)
                .host(nuevaBase.host)
                .port(nuevaBase.port)
                .build()

            return chain.proceed(
                originalRequest.newBuilder().url(nuevaUrl).build()
            )
        }
    }
}