package com.example.neto_android.ui.auth

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.example.neto_android.data.model.LoginRequest
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.data.network.SessionManager
import com.example.neto_android.databinding.BottomSheetLoginBinding
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch

/**
 * Modal inferior de autenticación y configuración de servidor.
 * Permite actualizar la IP:Puerto del backend en tiempo de ejecución,
 * envía POST /api/auth/login, valida que el usuario tenga rol PRODUCER
 * (incluyendo COOP_ADMIN) y rechaza cuentas exclusivas de SYS_ADMIN.
 */
class LoginBottomSheet(
    private val onLoginExitoso: () -> Unit
) : BottomSheetDialogFragment() {

    private var _binding: BottomSheetLoginBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetLoginBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val sessionManager = SessionManager(requireContext())

        // Precarga la URL actual del servidor (personalizada o por defecto de BuildConfig)
        binding.etServidorUrl.setText(sessionManager.obtenerBaseUrl())

        // Guarda la nueva dirección IP:Puerto sin necesidad de iniciar sesión
        // (útil si solo quieres consultar la pestaña Mercado como invitado)
        binding.btnGuardarServidor.setOnClickListener {
            val urlIngresada = binding.etServidorUrl.text?.toString().orEmpty()
            sessionManager.guardarBaseUrl(urlIngresada)

            // Refresca el campo con la URL ya normalizada (con http:// y diagonal final /)
            val urlNormalizada = sessionManager.obtenerBaseUrl()
            binding.etServidorUrl.setText(urlNormalizada)

            Toast.makeText(
                requireContext(),
                "Servidor actualizado: $urlNormalizada",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Dispara el flujo de autenticación
        binding.btnIniciarSesion.setOnClickListener {
            intentarLogin()
        }
    }

    private fun intentarLogin() {
        val context = requireContext()
        val sessionManager = SessionManager(context)

        // Guarda primero la dirección del servidor por si el usuario escribió una nueva IP
        // y pulsó directamente "Iniciar sesión" sin tocar "Guardar"
        val urlActual = binding.etServidorUrl.text?.toString().orEmpty()
        sessionManager.guardarBaseUrl(urlActual)
        binding.etServidorUrl.setText(sessionManager.obtenerBaseUrl())

        val correo = binding.etCorreo.text?.toString()?.trim().orEmpty()
        val contrasena = binding.etContrasena.text?.toString().orEmpty()

        // Validación básica antes de enviar petición HTTP
        if (correo.isBlank() || contrasena.isBlank()) {
            mostrarError("Ingresa tu correo electrónico y contraseña.")
            return
        }

        ocultarError()
        setCargando(true)

        val api = RetrofitClient.getApi(context)

        // Ejecuta la llamada de red en una corrutina ligada al ciclo de vida del modal
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val response = api.login(LoginRequest(correo, contrasena))

                if (response.isSuccessful && response.body() != null) {
                    val authData = response.body()!!
                    val roles = authData.usuario.roles

                    // Regla de negocio: solo se permiten cuentas con rol PRODUCER
                    // (COOP_ADMIN también posee ROLE_PRODUCER en el backend).
                    val esProductor = roles.any {
                        it.equals("ROLE_PRODUCER", ignoreCase = true) ||
                                it.equals("PRODUCER", ignoreCase = true)
                    }

                    if (!esProductor) {
                        // Bloquea explícitamente cuentas exclusivas de SYS_ADMIN
                        sessionManager.cerrarSesion()
                        mostrarError(
                            "Acceso denegado: la app móvil es exclusiva para productores. " +
                                    "Las funciones de administración del sistema (SYS_ADMIN) solo están disponibles en la web."
                        )
                    } else {
                        // Guarda el JWT y el perfil en SharedPreferences
                        sessionManager.guardarSesion(authData.token, authData.usuario)
                        dismiss()
                        onLoginExitoso()
                    }
                } else {
                    val mensaje = RetrofitClient.extraerMensajeError(
                        response.errorBody(),
                        "Credenciales incorrectas o cuenta inactiva."
                    )
                    mostrarError(mensaje)
                }
            } catch (e: Exception) {
                mostrarError("No se pudo conectar con el servidor (${e.localizedMessage ?: "error de red"}). Verifica que el backend esté activo.")
            } finally {
                if (_binding != null) {
                    setCargando(false)
                }
            }
        }
    }

    private fun mostrarError(mensaje: String) {
        binding.tvLoginError.text = mensaje
        binding.tvLoginError.visibility = View.VISIBLE
    }

    private fun ocultarError() {
        binding.tvLoginError.visibility = View.GONE
    }

    private fun setCargando(cargando: Boolean) {
        binding.btnIniciarSesion.isEnabled = !cargando
        binding.btnIniciarSesion.text = if (cargando) "" else "Iniciar sesión"
        binding.progressLogin.visibility = if (cargando) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}