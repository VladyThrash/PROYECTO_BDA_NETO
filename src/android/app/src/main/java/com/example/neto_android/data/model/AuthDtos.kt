package com.example.neto_android.data.model

// CONTRATOS DE AUTENTICACIÓN Y SESIÓN
// Equivalentes en Kotlin de AuthDtos.java del backend Spring Boot.
// Gson convierte automáticamente estas clases hacia y desde JSON.

/**
 * Cuerpo JSON enviado a POST /api/auth/login para autenticar al usuario.
 */
data class LoginRequest(
    val correoElectronico: String,
    val contrasena: String
)

/**
 * Datos básicos y permisos del usuario autenticado (devueltos en login y GET /api/auth/me).
 * Se usa en la app para verificar que tenga rol PRODUCER y bloquear cuentas exclusivamente SYS_ADMIN.
 */
data class PerfilUsuarioResponse(
    val idUsuario: Int,
    val nombreCompleto: String,
    val correoElectronico: String,
    val telefono: String?,
    val estadoCuenta: String?,
    val roles: List<String>,          // Ej. ["ROLE_PRODUCER"] o ["ROLE_PRODUCER", "ROLE_COOP_ADMIN"]
    val trustScore: Double,           // Puntaje de reputación sincronizado desde Neo4j (0.01 a 1.00)
    val esIndependiente: Boolean,     // true si no pertenece a una cooperativa verificada
    val idCooperativaAdmin: Int?      // ID de cooperativa si es COOP_ADMIN; null en caso contrario
)

/**
 * Respuesta completa de un inicio de sesión exitoso.
 * Contiene el token JWT que se guardará localmente y los datos del usuario.
 */
data class AuthResponse(
    val token: String,
    val tipoToken: String,            // Normalmente "Bearer"
    val expiraEnMs: Long,             // Tiempo de vida del token en milisegundos
    val usuario: PerfilUsuarioResponse
)