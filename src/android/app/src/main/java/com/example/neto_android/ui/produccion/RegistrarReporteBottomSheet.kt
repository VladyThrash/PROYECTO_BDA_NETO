package com.example.neto_android.ui.produccion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import com.example.neto_android.data.model.LoteResponse
import com.example.neto_android.data.model.RegistrarReporteRequest
import com.example.neto_android.data.model.ReportePrecioResponse
import com.example.neto_android.data.network.RetrofitClient
import com.example.neto_android.databinding.BottomSheetRegistrarReporteBinding
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Modal inferior para registrar el cierre de venta de un lote activo (POST /api/reportes).
 * Al enviarse, PostgreSQL descuenta el inventario y evalúa el precio contra la banda ML.
 */
class RegistrarReporteBottomSheet(
    private val lote: LoteResponse,
    private val onReporteRegistrado: (ReportePrecioResponse) -> Unit
) : BottomSheetDialogFragment() {

    private var _binding: BottomSheetRegistrarReporteBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetRegistrarReporteBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Encabezado con inventario disponible y banda ML de referencia
        binding.tvReporteSubtitulo.text = String.format(
            Locale.US,
            "%s · Disponible: %,.1f %s",
            lote.nombreProducto,
            lote.cantidadRemanente,
            lote.unidadMedida
        )

        val est = lote.estimacion
        if (est?.p50 != null) {
            binding.tvBandaReferenciaReporte.text = String.format(
                Locale.US,
                "Referencia ML del lote: P25 $%,.2f · P50 $%,.2f · P75 $%,.2f",
                est.p25 ?: 0.0,
                est.p50,
                est.p75 ?: 0.0
            )
            // Sugiere inicialmente la mediana P50 como precio de referencia
            binding.etPrecioCierre.setText(String.format(Locale.US, "%.2f", est.p50))
        } else {
            binding.tvBandaReferenciaReporte.visibility = View.GONE
        }

        binding.tilCantidadVendida.hint = "Cantidad vendida (${lote.unidadMedida})"

        // Botón rápido para autocompletar todo el inventario remanente del lote
        binding.btnVenderTodo.setOnClickListener {
            binding.etCantidadVendida.setText(String.format(Locale.US, "%.2f", lote.cantidadRemanente))
        }

        binding.btnConfirmarReporte.setOnClickListener {
            validarYRegistrar()
        }
    }

    private fun validarYRegistrar() {
        val precio = binding.etPrecioCierre.text?.toString()?.toDoubleOrNull()
        val cantidad = binding.etCantidadVendida.text?.toString()?.toDoubleOrNull()

        if (precio == null || precio <= 0.0) {
            mostrarError("Ingresa un precio unitario de cierre mayor a cero.")
            return
        }
        if (cantidad == null || cantidad <= 0.0) {
            mostrarError("Ingresa una cantidad vendida mayor a cero.")
            return
        }
        if (cantidad > lote.cantidadRemanente + 0.001) {
            mostrarError(
                String.format(
                    Locale.US,
                    "La cantidad vendida no puede superar el remanente disponible (%,.2f %s).",
                    lote.cantidadRemanente,
                    lote.unidadMedida
                )
            )
            return
        }

        ocultarError()
        setCargando(true)

        val request = RegistrarReporteRequest(
            idLote = lote.idLote,
            precioUnitarioCierre = precio,
            cantidadVendida = cantidad
        )

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val response = RetrofitClient.getApi(requireContext()).registrarReporte(request)
                if (response.isSuccessful && response.body() != null) {
                    val reporte = response.body()!!
                    dismiss()
                    onReporteRegistrado(reporte)
                } else {
                    mostrarError(
                        RetrofitClient.extraerMensajeError(
                            response.errorBody(),
                            "No se pudo registrar el reporte de venta."
                        )
                    )
                }
            } catch (e: Exception) {
                mostrarError("Error de conexión (${e.localizedMessage ?: "red"}). Intenta de nuevo.")
            } finally {
                if (_binding != null) {
                    setCargando(false)
                }
            }
        }
    }

    private fun mostrarError(mensaje: String) {
        binding.tvReporteError.text = mensaje
        binding.tvReporteError.visibility = View.VISIBLE
    }

    private fun ocultarError() {
        binding.tvReporteError.visibility = View.GONE
    }

    private fun setCargando(cargando: Boolean) {
        binding.btnConfirmarReporte.isEnabled = !cargando
        binding.btnConfirmarReporte.text = if (cargando) "" else "Registrar cierre"
        binding.progressReporte.visibility = if (cargando) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}