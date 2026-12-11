package com.example.neto_android.ui.produccion

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.lifecycle.lifecycleScope
import com.example.neto_android.data.model.CatalogoRegionResponse
import com.example.neto_android.data.model.CrearLoteRequest
import com.example.neto_android.data.model.LoteResponse
import com.example.neto_android.data.model.ProductoPerfilResponse
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.databinding.BottomSheetCrearLoteBinding
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Modal inferior para publicar un nuevo lote en el mercado (POST /api/lotes).
 * Solo permite elegir productos previamente habilitados en el perfil del productor.
 */
class CrearLoteBottomSheet(
    private val productosAutorizados: List<ProductoPerfilResponse>,
    private val regiones: List<CatalogoRegionResponse>,
    private val onLoteCreado: (LoteResponse) -> Unit
) : BottomSheetDialogFragment() {

    private var _binding: BottomSheetCrearLoteBinding? = null
    private val binding get() = _binding!!

    private var productoSeleccionado: ProductoPerfilResponse? = null
    private var regionSeleccionada: CatalogoRegionResponse? = null

    // Calendario con la fecha/hora de cosecha (inicia 1 minuto atrás para cumplir @PastOrPresent)
    private val calendarioCosecha: Calendar = Calendar.getInstance().apply {
        add(Calendar.MINUTE, -1)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetCrearLoteBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        configurarSelectores()
        configurarSelectorFechaHora()

        binding.btnPublicarLote.setOnClickListener {
            validarYPublicar()
        }
    }

    private fun configurarSelectores() {
        // Si el productor aún no tiene productos configurados, muestra advertencia y bloquea envío
        if (productosAutorizados.isEmpty()) {
            binding.tvAvisoSinProductos.visibility = View.VISIBLE
            binding.btnPublicarLote.isEnabled = false
        } else {
            val nombresProductos = productosAutorizados.map {
                "${it.nombreProducto} (${it.unidadMedida})"
            }
            binding.actvProductoLote.setAdapter(
                ArrayAdapter(requireContext(), android.R.layout.simple_dropdown_item_1line, nombresProductos)
            )
            binding.actvProductoLote.setOnItemClickListener { _, _, position, _ ->
                productoSeleccionado = productosAutorizados.getOrNull(position)
                productoSeleccionado?.let { prod ->
                    binding.tilCantidadInicial.hint = "Cantidad (${prod.unidadMedida})"
                    if (prod.capacidadMaximaJornada != null) {
                        binding.tilCantidadInicial.helperText =
                            String.format(Locale.US, "Capacidad máx. por jornada: %,.2f %s", prod.capacidadMaximaJornada, prod.unidadMedida)
                    } else {
                        binding.tilCantidadInicial.helperText = null
                    }
                }
            }
        }

        // Poblar selector de regiones
        binding.actvRegionLote.setAdapter(
            ArrayAdapter(requireContext(), android.R.layout.simple_dropdown_item_1line, regiones)
        )
        binding.actvRegionLote.setOnItemClickListener { _, _, position, _ ->
            regionSeleccionada = regiones.getOrNull(position)
        }
    }

    private fun configurarSelectorFechaHora() {
        actualizarTextoFechaVisible()

        binding.etFechaCosecha.setOnClickListener {
            val anio = calendarioCosecha.get(Calendar.YEAR)
            val mes = calendarioCosecha.get(Calendar.MONTH)
            val dia = calendarioCosecha.get(Calendar.DAY_OF_MONTH)

            val datePicker = DatePickerDialog(requireContext(), { _, y, m, d ->
                calendarioCosecha.set(Calendar.YEAR, y)
                calendarioCosecha.set(Calendar.MONTH, m)
                calendarioCosecha.set(Calendar.DAY_OF_MONTH, d)

                // Tras elegir fecha, abre selector de hora
                val hora = calendarioCosecha.get(Calendar.HOUR_OF_DAY)
                val minuto = calendarioCosecha.get(Calendar.MINUTE)
                TimePickerDialog(requireContext(), { _, h, min ->
                    calendarioCosecha.set(Calendar.HOUR_OF_DAY, h)
                    calendarioCosecha.set(Calendar.MINUTE, min)
                    calendarioCosecha.set(Calendar.SECOND, 0)
                    actualizarTextoFechaVisible()
                }, hora, minuto, true).show()
            }, anio, mes, dia)

            // Evita seleccionar fechas futuras en el calendario
            datePicker.datePicker.maxDate = System.currentTimeMillis()
            datePicker.show()
        }
    }

    private fun actualizarTextoFechaVisible() {
        val formatoLegible = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        binding.etFechaCosecha.setText(formatoLegible.format(calendarioCosecha.time))
    }

    private fun validarYPublicar() {
        val prod = productoSeleccionado
        val reg = regionSeleccionada
        val cantidad = binding.etCantidadInicial.text?.toString()?.toDoubleOrNull()

        if (prod == null) {
            mostrarError("Selecciona uno de tus productos autorizados.")
            return
        }
        if (reg == null) {
            mostrarError("Selecciona la región donde se produjo el lote.")
            return
        }
        if (cantidad == null || cantidad <= 0.0) {
            mostrarError("Ingresa una cantidad válida mayor a cero.")
            return
        }
        if (calendarioCosecha.timeInMillis > System.currentTimeMillis()) {
            mostrarError("La fecha y hora de cosecha no puede ser futura.")
            return
        }

        ocultarError()
        setCargando(true)

        // Formatea a ISO-8601 con zona horaria (ej. "2026-12-10T21:30:00-06:00") para OffsetDateTime
        val formatoIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val fechaIso = formatoIso.format(calendarioCosecha.time)

        val request = CrearLoteRequest(
            idProducto = prod.idProducto,
            idRegion = reg.idRegion,
            cantidadInicial = cantidad,
            fechaCosechaCaptura = fechaIso
        )

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val response = RetrofitClient.getApi(requireContext()).crearLote(request)
                if (response.isSuccessful && response.body() != null) {
                    val loteCreado = response.body()!!
                    dismiss()
                    onLoteCreado(loteCreado)
                } else {
                    mostrarError(
                        RetrofitClient.extraerMensajeError(
                            response.errorBody(),
                            "No se pudo publicar el lote."
                        )
                    )
                }
            } catch (e: Exception) {
                mostrarError("Error de conexión al publicar (${e.localizedMessage ?: "red"}). Verifica el servidor.")
            } finally {
                if (_binding != null) {
                    setCargando(false)
                }
            }
        }
    }

    private fun mostrarError(mensaje: String) {
        binding.tvCrearLoteError.text = mensaje
        binding.tvCrearLoteError.visibility = View.VISIBLE
    }

    private fun ocultarError() {
        binding.tvCrearLoteError.visibility = View.GONE
    }

    private fun setCargando(cargando: Boolean) {
        binding.btnPublicarLote.isEnabled = !cargando
        binding.btnPublicarLote.text = if (cargando) "" else "Publicar lote"
        binding.progressPublicarLote.visibility = if (cargando) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}