package com.example.neto_android.ui.perfil

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.neto_android.MainActivity
import com.example.neto_android.R
import com.example.neto_android.data.model.PerfilProductorResumenResponse
import com.example.neto_android.data.model.ProductoPerfilResponse
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.data.network.SessionManager
import com.example.neto_android.databinding.FragmentPerfilBinding
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Fragmento de la pestaña "Perfil".
 * Muestra los datos básicos del productor autenticado, su índice de confianza,
 * la cooperativa a la que pertenece, sus productos habilitados y el botón para cerrar sesión.
 */
class PerfilFragment : Fragment() {

    private var _binding: FragmentPerfilBinding? = null
    private val binding get() = _binding!!

    private lateinit var sessionManager: SessionManager

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPerfilBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        sessionManager = SessionManager(requireContext())

        // 1. Pinta de inmediato los datos cacheados en SharedPreferences para evitar pantalla vacía
        pintarDatosDesdeCache()

        // 2. Configura el gesto de deslizar hacia abajo para refrescar datos desde el backend
        binding.swipeRefreshPerfil.setColorSchemeResources(R.color.neto_primary)
        binding.swipeRefreshPerfil.setOnRefreshListener {
            cargarPerfilDesdeServidor()
        }

        // 3. Configura el botón de cierre de sesión con confirmación previa
        binding.btnCerrarSesion.setOnClickListener {
            confirmarCierreSesion()
        }

        // 4. Consulta GET /api/productor/perfil para traer la cooperativa y productos autorizados
        cargarPerfilDesdeServidor()
    }

    /**
     * Carga instantánea usando el PerfilUsuarioResponse guardado durante el login.
     */
    private fun pintarDatosDesdeCache() {
        val usuario = sessionManager.obtenerUsuario() ?: return

        binding.tvNombreProductor.text = usuario.nombreCompleto
        binding.tvCorreoProductor.text = usuario.correoElectronico
        binding.tvTrustScore.text = String.format(Locale.US, "%.2f", usuario.trustScore)

        val esCoopAdmin = usuario.roles.any {
            it.equals("ROLE_COOP_ADMIN", ignoreCase = true) ||
                    it.equals("COOP_ADMIN", ignoreCase = true)
        }
        binding.tvRolUsuario.text = if (esCoopAdmin) {
            "Productor · Admin de Cooperativa"
        } else {
            "Productor"
        }

        if (usuario.esIndependiente) {
            binding.tvCooperativaNombre.text = "Productor Independiente"
            binding.tvCooperativaDetalle.text = "Operación directa sin afiliación a cooperativa."
        }
    }

    /**
     * Consulta la ficha completa del productor en Spring Boot (GET /api/productor/perfil).
     */
    private fun cargarPerfilDesdeServidor() {
        binding.swipeRefreshPerfil.isRefreshing = true

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val response = RetrofitClient.getApi(requireContext()).obtenerPerfilProductor()
                if (response.isSuccessful && response.body() != null) {
                    actualizarVistaConPerfilCompleto(response.body()!!)
                }
            } catch (_: Exception) {
                // Si falla la red, conserva los datos cacheados ya mostrados en pantalla
            } finally {
                if (_binding != null) {
                    binding.swipeRefreshPerfil.isRefreshing = false
                }
            }
        }
    }

    /**
     * Actualiza las tarjetas de identidad, cooperativa y chips de productos con la respuesta real.
     */
    private fun actualizarVistaConPerfilCompleto(perfil: PerfilProductorResumenResponse) {
        binding.tvNombreProductor.text = perfil.nombreCompleto
        binding.tvCorreoProductor.text = perfil.correoElectronico
        binding.tvTrustScore.text = String.format(Locale.US, "%.2f", perfil.trustScore)

        // Actualiza la tarjeta de afiliación / cooperativa
        if (!perfil.esIndependiente && !perfil.nombreCooperativa.isNullOrBlank()) {
            binding.tvCooperativaNombre.text = perfil.nombreCooperativa
            val registro = perfil.codigoRegistroCooperativa ?: "Verificada"
            binding.tvCooperativaDetalle.text = "Registro oficial: $registro"
        } else {
            binding.tvCooperativaNombre.text = "Productor Independiente"
            binding.tvCooperativaDetalle.text = "Operación directa sin afiliación a cooperativa."
        }

        // Renderiza los productos que el productor tiene habilitados para publicar lotes
        renderizarChipsProductos(perfil.productos)
    }

    /**
     * Crea un Chip visual por cada producto habilitado en el perfil del productor.
     */
    private fun renderizarChipsProductos(productos: List<ProductoPerfilResponse>) {
        binding.chipGroupProductos.removeAllViews()

        if (productos.isEmpty()) {
            binding.tvSinProductos.visibility = View.VISIBLE
            return
        }

        binding.tvSinProductos.visibility = View.GONE
        for (prod in productos) {
            val chip = Chip(requireContext()).apply {
                text = "${prod.nombreProducto} (${prod.unidadMedida})"
                isClickable = false
                isCheckable = false
            }
            binding.chipGroupProductos.addView(chip)
        }
    }

    /**
     * Muestra un diálogo sencillo antes de borrar el JWT local y volver a Mercado.
     */
    private fun confirmarCierreSesion() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Cerrar sesión")
            .setMessage("¿Deseas salir de tu cuenta en este dispositivo?")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Cerrar sesión") { _, _ ->
                // Delega a MainActivity para limpiar SessionManager, refrescar toolbar y volver a Mercado
                (activity as? MainActivity)?.cerrarSesionYVolverAMercado()
            }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}