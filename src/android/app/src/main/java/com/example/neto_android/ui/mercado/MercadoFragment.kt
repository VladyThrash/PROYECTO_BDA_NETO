package com.example.neto_android.ui.mercado

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.neto_android.R
import com.example.neto_android.data.model.CatalogoProductoResponse
import com.example.neto_android.data.model.CatalogoRegionResponse
import com.example.neto_android.data.model.ResumenMercadoRegionResponse
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.databinding.FragmentMercadoBinding
import com.google.android.material.slider.Slider
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * Fragmento de la pestaña "Mercado".
 * Muestra el resumen agregado de precios (P25, P50, P75) por producto y microrregión,
 * con filtros dinámicos sincronizados contra GET /api/ofertas/resumen.
 */
class MercadoFragment : Fragment() {

    private var _binding: FragmentMercadoBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: ResumenMercadoAdapter

    // Catálogos cargados desde el backend para mapear nombre seleccionado -> ID
    private var listaProductos: List<CatalogoProductoResponse> = emptyList()
    private var listaRegiones: List<CatalogoRegionResponse> = emptyList()

    // Estado actual de los filtros (null significa "sin filtrar")
    private var idProductoSeleccionado: Int? = null
    private var idRegionSeleccionada: Int? = null
    private var trustMinimoSeleccionado: Double? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMercadoBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        configurarRecyclerView()
        configurarFiltros()
        cargarDatosIniciales()
    }

    private fun configurarRecyclerView() {
        adapter = ResumenMercadoAdapter()
        binding.rvResumenMercado.layoutManager = LinearLayoutManager(requireContext())
        binding.rvResumenMercado.adapter = adapter

        binding.swipeRefreshMercado.setColorSchemeResources(R.color.neto_primary)
        binding.swipeRefreshMercado.setOnRefreshListener {
            // Si los catálogos fallaron al abrir (sin conexión previa), los vuelve a pedir
            if (listaProductos.isEmpty() || listaRegiones.isEmpty()) {
                cargarDatosIniciales()
            } else {
                cargarResumenMercado()
            }
        }
    }

    private fun configurarFiltros() {
        // Inicializa ambos menús desde el arranque para que nunca queden sin adaptador
        poblarDropdownProductos(emptyList())
        poblarDropdownRegiones(emptyList())

        // 1. Selección de producto en el menú desplegable
        binding.actvFiltroProducto.setOnItemClickListener { _, _, position, _ ->
            // La posición 0 siempre corresponde a "Todos"
            idProductoSeleccionado = if (position == 0) {
                null
            } else {
                listaProductos.getOrNull(position - 1)?.idProducto
            }
            cargarResumenMercado()
        }

        // 2. Selección de microrregión en el menú desplegable
        binding.actvFiltroRegion.setOnItemClickListener { _, _, position, _ ->
            // La posición 0 siempre corresponde a "Todas"
            idRegionSeleccionada = if (position == 0) {
                null
            } else {
                listaRegiones.getOrNull(position - 1)?.idRegion
            }
            cargarResumenMercado()
        }

        // 3. Actualiza la etiqueta mientras el usuario desliza el Slider de Trust Score
        binding.sliderTrustMinimo.addOnChangeListener { _, value, _ ->
            binding.tvLabelTrustMinimo.text = if (value <= 0.01f) {
                "Confianza mín: Todas"
            } else {
                String.format(Locale.US, "Confianza mín: ≥ %.2f", value)
            }
        }

        // 4. Dispara la petición REST solo cuando el usuario suelta el Slider (evita saturar la red)
        binding.sliderTrustMinimo.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit

            override fun onStopTrackingTouch(slider: Slider) {
                val valor = slider.value.toDouble()
                trustMinimoSeleccionado = if (valor <= 0.01) null else valor
                cargarResumenMercado()
            }
        })

        // 5. Botón "Limpiar" restablece los 3 filtros y recarga el mercado completo
        binding.btnLimpiarFiltros.setOnClickListener {
            idProductoSeleccionado = null
            idRegionSeleccionada = null
            trustMinimoSeleccionado = null

            binding.actvFiltroProducto.setText("Todos", false)
            binding.actvFiltroRegion.setText("Todas", false)
            binding.sliderTrustMinimo.value = 0.0f
            binding.tvLabelTrustMinimo.text = "Confianza mín: Todas"

            if (listaProductos.isEmpty() || listaRegiones.isEmpty()) {
                cargarDatosIniciales()
            } else {
                cargarResumenMercado()
            }
        }
    }

    /**
     * Descarga en paralelo los catálogos (productos y regiones) y el resumen inicial del mercado.
     */
    private fun cargarDatosIniciales() {
        binding.swipeRefreshMercado.isRefreshing = true
        val api = RetrofitClient.getApi(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                supervisorScope {
                    val deferredProductos = async { api.listarProductos() }
                    val deferredRegiones = async { api.listarRegiones() }
                    val deferredResumen = async { api.obtenerResumenMercado() }

                    val respProductos = deferredProductos.await()
                    val respRegiones = deferredRegiones.await()
                    val respResumen = deferredResumen.await()

                    if (respProductos.isSuccessful && respProductos.body() != null) {
                        listaProductos = respProductos.body()!!
                        poblarDropdownProductos(listaProductos)
                    }

                    if (respRegiones.isSuccessful && respRegiones.body() != null) {
                        listaRegiones = respRegiones.body()!!
                        poblarDropdownRegiones(listaRegiones)
                    }

                    if (respResumen.isSuccessful && respResumen.body() != null) {
                        mostrarResultados(respResumen.body()!!)
                    } else {
                        mostrarEstadoVacio(
                            "No se pudo cargar el mercado",
                            RetrofitClient.extraerMensajeError(respResumen.errorBody())
                        )
                    }
                }
            } catch (_: Exception) {
                mostrarEstadoVacio(
                    "Sin conexión con el servidor",
                    "Configura la IP del servidor en «Entrar» y desliza hacia abajo para intentar de nuevo."
                )
            } finally {
                if (_binding != null) {
                    binding.swipeRefreshMercado.isRefreshing = false
                }
            }
        }
    }

    /**
     * Consulta GET /api/ofertas/resumen aplicando los filtros activos.
     */
    private fun cargarResumenMercado() {
        binding.swipeRefreshMercado.isRefreshing = true
        val api = RetrofitClient.getApi(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val response = api.obtenerResumenMercado(
                    idProducto = idProductoSeleccionado,
                    idRegion = idRegionSeleccionada,
                    trustMinimo = trustMinimoSeleccionado
                )

                if (response.isSuccessful && response.body() != null) {
                    mostrarResultados(response.body()!!)
                } else {
                    mostrarEstadoVacio(
                        "Error al consultar precios",
                        RetrofitClient.extraerMensajeError(response.errorBody())
                    )
                }
            } catch (_: Exception) {
                mostrarEstadoVacio(
                    "Sin conexión con el servidor",
                    "Desliza hacia abajo para volver a intentar."
                )
            } finally {
                if (_binding != null) {
                    binding.swipeRefreshMercado.isRefreshing = false
                }
            }
        }
    }

    private fun poblarDropdownProductos(productos: List<CatalogoProductoResponse>) {
        val opciones = listOf("Todos") + productos.map { it.toString() }
        val arrayAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_dropdown_item_1line,
            opciones
        )
        binding.actvFiltroProducto.setAdapter(arrayAdapter)
    }

    private fun poblarDropdownRegiones(regiones: List<CatalogoRegionResponse>) {
        val opciones = listOf("Todas") + regiones.map { it.toString() }
        val arrayAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_dropdown_item_1line,
            opciones
        )
        binding.actvFiltroRegion.setAdapter(arrayAdapter)
    }

    private fun mostrarResultados(items: List<ResumenMercadoRegionResponse>) {
        if (items.isEmpty()) {
            mostrarEstadoVacio(
                "Sin ofertas activas",
                "No hay lotes publicados con los filtros seleccionados. Prueba ampliar la búsqueda."
            )
        } else {
            binding.layoutEstadoVacio.visibility = View.GONE
            binding.rvResumenMercado.visibility = View.VISIBLE
            adapter.submitList(items)
        }
    }

    private fun mostrarEstadoVacio(titulo: String, mensaje: String) {
        adapter.submitList(emptyList())
        binding.rvResumenMercado.visibility = View.GONE
        binding.tvTituloVacio.text = titulo
        binding.tvMensajeVacio.text = mensaje
        binding.layoutEstadoVacio.visibility = View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}