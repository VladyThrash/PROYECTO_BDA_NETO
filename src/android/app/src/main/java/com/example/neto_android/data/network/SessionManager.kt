package com.example.neto_android.data.network

import android.content.Context
import com.example.neto_android.data.model.PerfilUsuarioResponse
import com.google.gson.Gson
import com.example.neto_android.BuildConfig

/**
 * Administra la persistencia local de la sesión usando SharedPreferences.
 * Guarda el token JWT y el perfil serializado en JSON para que el usuario
 * no tenga que volver a iniciar sesión cada vez que cierra y abre la app.
 */
class SessionManager(context: Context) {

    // Archivo XML privado dentro del almacenamiento interno de la app
    private val prefs = context.getSharedPreferences("neto_session_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val KEY_TOKEN = "jwt_token"
        private const val KEY_USER = "user_profile"
        private const val KEY_BASE_URL = "custom_base_url"
    }

    /** Almacena el token JWT y los datos del usuario tras un login exitoso. */
    fun guardarSesion(token: String, usuario: PerfilUsuarioResponse) {
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_USER, gson.toJson(usuario))
            .apply()
    }

    /** Actualiza los datos cacheados del usuario (por ejemplo, si cambió su trustScore). */
    fun actualizarUsuario(usuario: PerfilUsuarioResponse) {
        prefs.edit()
            .putString(KEY_USER, gson.toJson(usuario))
            .apply()
    }

    /** Recupera el token JWT guardado, o null si está en modo invitado. */
    fun obtenerToken(): String? = prefs.getString(KEY_TOKEN, null)

    /** Reconstruye el objeto PerfilUsuarioResponse desde el JSON guardado localmente. */
    fun obtenerUsuario(): PerfilUsuarioResponse? {
        val json = prefs.getString(KEY_USER, null) ?: return null
        return runCatching { gson.fromJson(json, PerfilUsuarioResponse::class.java) }.getOrNull()
    }

    /** Indica si existe un token activo almacenado en el dispositivo. */
    fun estaAutenticado(): Boolean = !obtenerToken().isNullOrBlank()

    /** Borra el token y los datos de usuario al cerrar sesión. */
    fun cerrarSesion() {
        prefs.edit().clear().apply()
    }

    /** Guarda la URL del servidor asegurando el prefijo http:// y la diagonal final. */
    fun guardarBaseUrl(rawUrl: String) {
        var limpia = rawUrl.trim()
        if (limpia.isBlank()) {
            prefs.edit().remove(KEY_BASE_URL).apply()
            return
        }
        if (!limpia.startsWith("http://") && !limpia.startsWith("https://")) {
            limpia = "http://$limpia"
        }
        if (!limpia.endsWith("/")) {
            limpia = "$limpia/"
        }
        prefs.edit().putString(KEY_BASE_URL, limpia).apply()
    }

    /** Devuelve la URL configurada por el usuario o la definida por defecto en Gradle. */
    fun obtenerBaseUrl(): String {
        return prefs.getString(KEY_BASE_URL, null) ?: BuildConfig.BASE_URL
    }
}