package com.example.neto_android

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.data.network.SessionManager
import com.example.neto_android.databinding.ActivityMainBinding
import com.example.neto_android.ui.auth.LoginBottomSheet
import com.example.neto_android.ui.mercado.MercadoFragment
import com.example.neto_android.ui.perfil.PerfilFragment
import com.example.neto_android.ui.produccion.ProduccionFragment
import kotlinx.coroutines.launch

/**
 * Actividad única (Single-Activity Architecture) que coordina:
 * 1. El estado de autenticación (invitado vs. productor autenticado).
 * 2. El cambio entre las 3 pestañas: Mercado, Mi Producción y Perfil.
 * 3. La apertura del modal de inicio de sesión cuando se intenta entrar a rutas protegidas.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var sessionManager: SessionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        sessionManager = SessionManager(this)

        configurarBarraSuperior()
        configurarNavegacionInferior()
        actualizarEstadoUiSesion()

        // Si había un token guardado de una sesión anterior, lo revalida con GET /api/auth/me
        if (sessionManager.estaAutenticado()) {
            validarSesionEnServidor()
        }

        // Abre "Mercado" por defecto al iniciar la aplicación
        if (savedInstanceState == null) {
            binding.bottomNavigation.selectedItemId = R.id.nav_mercado
        }
    }

    private fun configurarBarraSuperior() {
        binding.btnTopAuth.setOnClickListener {
            if (sessionManager.estaAutenticado()) {
                // Si ya inició sesión, el botón superior lo lleva directo a su Perfil
                binding.bottomNavigation.selectedItemId = R.id.nav_perfil
            } else {
                abrirModalLogin()
            }
        }
    }

    private fun configurarNavegacionInferior() {
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_mercado -> {
                    // Mercado es público: accesible como invitado o autenticado
                    reemplazarFragmento(MercadoFragment())
                    true
                }
                R.id.nav_produccion -> {
                    // Mi Producción requiere sesión de productor activa
                    if (!sessionManager.estaAutenticado()) {
                        abrirModalLogin {
                            binding.bottomNavigation.selectedItemId = R.id.nav_produccion
                        }
                        false
                    } else {
                        reemplazarFragmento(ProduccionFragment())
                        true
                    }
                }
                R.id.nav_perfil -> {
                    // Perfil requiere sesión de productor activa
                    if (!sessionManager.estaAutenticado()) {
                        abrirModalLogin {
                            binding.bottomNavigation.selectedItemId = R.id.nav_perfil
                        }
                        false
                    } else {
                        reemplazarFragmento(PerfilFragment())
                        true
                    }
                }
                else -> false
            }
        }
    }

    /**
     * Abre el modal inferior de inicio de sesión y ejecuta una acción opcional al autenticar.
     */
    fun abrirModalLogin(onSuccess: (() -> Unit)? = null) {
        // Evita abrir dos modales simultáneos si el usuario pulsa rápido
        if (supportFragmentManager.findFragmentByTag("LoginBottomSheet") != null) return

        val modal = LoginBottomSheet {
            actualizarEstadoUiSesion()
            Toast.makeText(this, "Sesión iniciada correctamente", Toast.LENGTH_SHORT).show()
            onSuccess?.invoke()
        }
        modal.show(supportFragmentManager, "LoginBottomSheet")
    }

    /**
     * Actualiza el subtítulo de la barra superior y el botón derecho según la sesión actual.
     */
    fun actualizarEstadoUiSesion() {
        val usuario = sessionManager.obtenerUsuario()
        if (sessionManager.estaAutenticado() && usuario != null) {
            val primerNombre = usuario.nombreCompleto.substringBefore(" ")
            binding.toolbar.subtitle = "Productor: $primerNombre"
            binding.btnTopAuth.text = "Mi cuenta"
        } else {
            binding.toolbar.subtitle = "Precios de referencia"
            binding.btnTopAuth.text = "Entrar"
        }
    }

    /**
     * Llama desde PerfilFragment al pulsar "Cerrar sesión".
     */
    fun cerrarSesionYVolverAMercado() {
        sessionManager.cerrarSesion()
        actualizarEstadoUiSesion()
        binding.bottomNavigation.selectedItemId = R.id.nav_mercado
        Toast.makeText(this, "Sesión cerrada", Toast.LENGTH_SHORT).show()
    }

    /**
     * Verifica silenciosamente que el token guardado siga siendo válido en Spring Boot
     * y que el usuario conserve el rol PRODUCER.
     */
    private fun validarSesionEnServidor() {
        lifecycleScope.launch {
            try {
                val response = RetrofitClient.getApi(this@MainActivity).obtenerMiUsuario()
                if (response.isSuccessful && response.body() != null) {
                    val perfil = response.body()!!
                    val esProductor = perfil.roles.any {
                        it.equals("ROLE_PRODUCER", ignoreCase = true) ||
                                it.equals("PRODUCER", ignoreCase = true)
                    }
                    if (esProductor) {
                        sessionManager.actualizarUsuario(perfil)
                        actualizarEstadoUiSesion()
                    } else {
                        cerrarSesionYVolverAMercado()
                    }
                } else if (response.code() == 401 || response.code() == 403) {
                    // Token expirado o inválido
                    cerrarSesionYVolverAMercado()
                }
            } catch (_: Exception) {
                // Si no hay red temporalmente, conserva la sesión cacheada
            }
        }
    }

    private fun reemplazarFragmento(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }
}