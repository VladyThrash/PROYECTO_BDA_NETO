package com.example.neto_android.ui.produccion

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.neto_android.R
import com.example.neto_android.data.model.LoteResponse
import com.example.neto_android.databinding.ItemMiLoteBinding
import java.util.Locale

/**
 * Adaptador del RecyclerView de "Mi Producción".
 * Dibuja cada lote propio con su inventario remanente, banda de precios ML
 * y habilita el botón "Reportar cierre de venta" solo si el lote sigue activo.
 */
class MisLotesAdapter(
    private val onReportarVentaClick: (LoteResponse) -> Unit
) : ListAdapter<LoteResponse, MisLotesAdapter.LoteViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LoteViewHolder {
        val binding = ItemMiLoteBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return LoteViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LoteViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class LoteViewHolder(
        private val binding: ItemMiLoteBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: LoteResponse) {
            val ctx = binding.root.context

            // 1. Título del producto y ubicación
            binding.tvProductoLote.text = "${item.nombreProducto} (${item.unidadMedida})"
            binding.tvRegionLote.text = "Lote #${item.idLote} · ${item.nombreRegion}"

            // 2. Inventario remanente frente al inicial
            binding.tvInventarioLote.text = String.format(
                Locale.US,
                "Disponible: %,.1f / %,.1f %s",
                item.cantidadRemanente,
                item.cantidadInicial,
                item.unidadMedida
            )

            // 3. Banda de referencia calculada por FastAPI al publicar el lote
            val est = item.estimacion
            binding.tvLoteP25.text = formatearMoneda(est?.p25)
            binding.tvLoteP50.text = formatearMoneda(est?.p50)
            binding.tvLoteP75.text = formatearMoneda(est?.p75)

            // 4. Estado visual del lote ("disponible", "agotado", "expirado") y visibilidad del botón
            val esDisponible = (item.estadoLote.equals("disponible", ignoreCase = true) ||
                    item.estadoLote.equals("activo", ignoreCase = true)) &&
                    item.cantidadRemanente > 0.0

            binding.tvEstadoLoteBadge.text = item.estadoLote.uppercase(Locale.ROOT)
            if (esDisponible) {
                binding.tvEstadoLoteBadge.setTextColor(ContextCompat.getColor(ctx, R.color.neto_primary))
                binding.tvEstadoLoteBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.neto_primary_container))
                binding.btnReportarVenta.visibility = View.VISIBLE
                binding.btnReportarVenta.setOnClickListener { onReportarVentaClick(item) }
            } else {
                binding.tvEstadoLoteBadge.setTextColor(ContextCompat.getColor(ctx, R.color.neto_text_secondary))
                binding.tvEstadoLoteBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.neto_background))
                binding.btnReportarVenta.visibility = View.GONE
            }
        }

        private fun formatearMoneda(valor: Double?): String {
            return if (valor != null) String.format(Locale.US, "$%,.2f", valor) else "--"
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<LoteResponse>() {
        override fun areItemsTheSame(oldItem: LoteResponse, newItem: LoteResponse): Boolean =
            oldItem.idLote == newItem.idLote

        override fun areContentsTheSame(oldItem: LoteResponse, newItem: LoteResponse): Boolean =
            oldItem == newItem
    }
}