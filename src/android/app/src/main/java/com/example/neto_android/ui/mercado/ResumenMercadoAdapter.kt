package com.example.neto_android.ui.mercado

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.neto_android.R
import com.example.neto_android.data.model.ResumenMercadoRegionResponse
import com.example.neto_android.databinding.ItemResumenMercadoBinding
import java.util.Locale

/**
 * Adaptador del RecyclerView de Mercado.
 * Usa ListAdapter + DiffUtil para actualizar únicamente las tarjetas que cambian
 * cuando el usuario aplica filtros o refresca la lista.
 */
class ResumenMercadoAdapter :
    ListAdapter<ResumenMercadoRegionResponse, ResumenMercadoAdapter.ResumenViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ResumenViewHolder {
        val binding = ItemResumenMercadoBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ResumenViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ResumenViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ResumenViewHolder(
        private val binding: ItemResumenMercadoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ResumenMercadoRegionResponse) {
            val ctx = binding.root.context

            // 1. Producto con su unidad de medida y ubicación geográfica
            binding.tvProductoNombre.text = "${item.nombreProducto} (${item.unidadMedida})"
            binding.tvRegionNombre.text = if (!item.municipio.isNullOrBlank() &&
                !item.municipio.equals(item.nombreRegion, ignoreCase = true)
            ) {
                "${item.nombreRegion} · ${item.municipio}"
            } else {
                item.nombreRegion
            }

            // 2. Precios de la banda cuantílica (P25, P50, P75)
            binding.tvPrecioP25.text = formatearMoneda(item.promedioP25)
            binding.tvPrecioP50.text = formatearMoneda(item.promedioP50)
            binding.tvPrecioP75.text = formatearMoneda(item.promedioP75)

            // 3. Volumen agregado y cantidad de lotes activos en esa plaza
            val etiquetaLotes = if (item.totalLotesActivos == 1L) "1 lote" else "${item.totalLotesActivos} lotes"
            val volumenTexto = String.format(Locale.US, "%,.1f %s disp.", item.volumenTotalDisponible, item.unidadMedida)
            binding.tvVolumenLotes.text = "$etiquetaLotes · $volumenTexto"

            // 4. Trust Score promedio de los productores en esa plaza
            binding.tvTrustPromedio.text = if (item.trustScorePromedio != null) {
                String.format(Locale.US, "Confianza: %.2f", item.trustScorePromedio)
            } else {
                "Confianza: --"
            }

            // 5. Etiqueta visual de tendencia y variación porcentual
            configurarBadgeTendencia(item.tendenciaDominante, item.variacionPorcentualPromedio, ctx)
        }

        private fun formatearMoneda(valor: Double?): String {
            return if (valor != null) {
                String.format(Locale.US, "$%,.2f", valor)
            } else {
                "--"
            }
        }

        private fun configurarBadgeTendencia(
            tendencia: String?,
            variacion: Double?,
            ctx: android.content.Context
        ) {
            val varTexto = if (variacion != null) {
                String.format(Locale.US, " %+.1f%%", variacion)
            } else {
                ""
            }

            when (tendencia?.uppercase(Locale.ROOT)) {
                "ALZA" -> {
                    binding.tvTendenciaBadge.text = "▲ ALZA$varTexto"
                    binding.tvTendenciaBadge.setTextColor(ContextCompat.getColor(ctx, R.color.neto_primary))
                    binding.tvTendenciaBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.neto_primary_container))
                }
                "BAJA" -> {
                    binding.tvTendenciaBadge.text = "▼ BAJA$varTexto"
                    binding.tvTendenciaBadge.setTextColor(ContextCompat.getColor(ctx, R.color.neto_warning))
                    binding.tvTendenciaBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.neto_warning_bg))
                }
                else -> {
                    val etiqueta = tendencia?.uppercase(Locale.ROOT) ?: "ESTABLE"
                    binding.tvTendenciaBadge.text = "● $etiqueta$varTexto"
                    binding.tvTendenciaBadge.setTextColor(ContextCompat.getColor(ctx, R.color.neto_text_secondary))
                    binding.tvTendenciaBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.neto_background))
                }
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<ResumenMercadoRegionResponse>() {
        override fun areItemsTheSame(
            oldItem: ResumenMercadoRegionResponse,
            newItem: ResumenMercadoRegionResponse
        ): Boolean = oldItem.idProducto == newItem.idProducto && oldItem.idRegion == newItem.idRegion

        override fun areContentsTheSame(
            oldItem: ResumenMercadoRegionResponse,
            newItem: ResumenMercadoRegionResponse
        ): Boolean = oldItem == newItem
    }
}