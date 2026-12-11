package com.example.neto_android.ui.produccion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.neto_android.R
import com.example.neto_android.data.model.CatalogoRegionResponse
import com.example.neto_android.data.model.LoteResponse
import com.example.neto_android.data.model.ProductoPerfilResponse
import com.example.neto_android.data.model.ReportePrecioResponse
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.databinding.FragmentProduccionBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * Fragmento de la pestaña "Mi Producción".
 * Permite al productor autenticado:
 * 1. Consultar el estado e inventario remanente de sus lotes (GET /api/lotes/mios).
 * 2. Publicar un nuevo lote (POST /api/lotes).
 * 3. Registrar cierres de venta sobre lotes activos (POST /api/reportes).
 */
class ProduccionFragment : Fragment() {

    private var _binding: FragmentProduccionBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: MisLotesAdapter

    // Catálogos necesarios para el formulario de creación de lotes
    private var productosAutorizados: List<ProductoPerfilResponse> = emptyList()
    private var regiones: List<CatalogoRegionResponse> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProduccionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        configurarRecyclerView()
        configurarAcciones()
        cargarDatosProduccion()
    }

    private fun configurarRecyclerView() {
        adapter = MisLotesAdapter { loteSeleccionado ->
            abrirModalRegistrarReporte(loteSeleccionado)
        }
        binding.rvMisLotes.layoutManager = LinearLayoutManager(requireContext())
        binding.rvMisLotes.adapter = adapter

        binding.swipeRefreshProduccion.setColorSchemeResources(R.color.neto_primary)
        binding.swipeRefreshProduccion.setOnRefreshListener {
            cargarDatosProduccion()
        }
    }

    private fun configurarAcciones() {
        binding.fabNuevoLote.setOnClickListener {
            if (parentFragmentManager.findFragmentByTag("CrearLoteBottomSheet") != null) return@setOnClickListener

            val modal = CrearLoteBottomSheet(
                productosAutorizados = productosAutorizados,
                regiones = regiones
            ) { loteCreado ->
                // Tras publicar, recarga la lista y muestra la banda ML estimada
                cargarDatosProduccion()
                mostrarResumenLoteCreado(loteCreado)
            }
            modal.show(parentFragmentManager, "CrearLoteBottomSheet")
        }
    }

    private fun abrirModalRegistrarReporte(lote: LoteResponse) {
        if (parentFragmentManager.findFragmentByTag("RegistrarReporteBottomSheet") != null) return

        val modal = RegistrarReporteBottomSheet(lote) { reporte ->
            // Tras reportar cierre, actualiza el inventario y muestra el resultado del trigger
            cargarDatosProduccion()
            mostrarResultadoAuditoriaReporte(reporte)
        }
        modal.show(parentFragmentManager, "RegistrarReporteBottomSheet")
    }

    /**
     * Descarga en paralelo los lotes propios, los productos autorizados del productor y las regiones.
     */
    private fun cargarDatosProduccion() {
        binding.swipeRefreshProduccion.isRefreshing = true
        val api = RetrofitClient.getApi(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                supervisorScope {
                    val deferredLotes = async { api.listarMisLotes() }
                    val deferredProductos = async { api.listarMisProductosAutorizados() }
                    val deferredRegiones = async { api.listarRegiones() }

                    val respLotes = deferredLotes.await()
                    val respProductos = deferredProductos.await()
                    val respRegiones = deferredRegiones.await()

                    if (respProductos.isSuccessful && respProductos.body() != null) {
                        productosAutorizados = respProductos.body()!!
                    }
                    if (respRegiones.isSuccessful && respRegiones.body() != null) {
                        regiones = respRegiones.body()!!
                    }

                    if (respLotes.isSuccessful && respLotes.body() != null) {
                        mostrarLotes(respLotes.body()!!)
                    } else {
                        mostrarEstadoVacio(
                            "No se pudieron cargar tus lotes",
                            RetrofitClient.extraerMensajeError(respLotes.errorBody())
                        )
                    }
                }
            } catch (_: Exception) {
                mostrarEstadoVacio(
                    "Sin conexión con el servidor",
                    "Desliza hacia abajo para volver a intentar."
                )
            } finally {
                if (_binding != null) {
                    binding.swipeRefreshProduccion.isRefreshing = false
                }
            }
        }
    }

    private fun mostrarLotes(lotes: List<LoteResponse>) {
        val disponibles = lotes.count {
            (it.estadoLote.equals("disponible", ignoreCase = true) ||
                    it.estadoLote.equals("activo", ignoreCase = true)) &&
                    it.cantidadRemanente > 0.0
        }
        binding.tvResumenLotes.text = "$disponibles disponibles · ${lotes.size} en total"

        if (lotes.isEmpty()) {
            mostrarEstadoVacio(
                "Aún no tienes lotes",
                "Presiona «Nuevo lote» para publicar tu cosecha o captura y obtener su precio de referencia."
            )
        } else {
            binding.layoutEstadoVacio.visibility = View.GONE
            binding.rvMisLotes.visibility = View.VISIBLE
            adapter.submitList(lotes)
        }
    }

    private fun mostrarEstadoVacio(titulo: String, mensaje: String) {
        adapter.submitList(emptyList())
        binding.rvMisLotes.visibility = View.GONE
        binding.tvTituloVacio.text = titulo
        binding.tvMensajeVacio.text = mensaje
        binding.layoutEstadoVacio.visibility = View.VISIBLE
    }

    /**
     * Informa al productor el precio de referencia calculado por el modelo ML tras publicar.
     */
    private fun mostrarResumenLoteCreado(lote: LoteResponse) {
        val p50 = lote.estimacion?.p50
        val mensaje = if (p50 != null) {
            String.format(
                Locale.US,
                "Tu lote #%d de %s quedó publicado.\n\nPrecio justo de referencia (P50): $%,.2f / %s",
                lote.idLote,
                lote.nombreProducto,
                p50,
                lote.unidadMedida
            )
        } else {
            "Tu lote #${lote.idLote} de ${lote.nombreProducto} quedó publicado en el mercado."
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Lote publicado")
            .setMessage(mensaje)
            .setPositiveButton("Entendido", null)
            .show()
    }

    /**
     * Muestra el veredicto devuelto por los triggers antifraude de PostgreSQL al cerrar una venta.
     */
    private fun mostrarResultadoAuditoriaReporte(reporte: ReportePrecioResponse) {
        val detalleEstado = when (reporte.estadoValidacion.lowercase(Locale.ROOT)) {
            "aprobado" -> "Tu cierre fue aprobado automáticamente y ya alimenta el índice de precios de la plaza."
            "cuarentena" -> "El precio reportado se aleja de la banda esperada, por lo que quedó retenido en cuarentena para revisión de tu cooperativa."
            else -> "El cierre quedó registrado con estado: ${reporte.estadoValidacion}."
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Cierre de venta registrado")
            .setMessage(detalleEstado)
            .setPositiveButton("Aceptar", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}