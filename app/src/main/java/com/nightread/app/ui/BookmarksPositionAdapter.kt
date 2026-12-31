package com.nightread.app.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.nightread.app.data.ProgressHistoryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class BookPositionAdapter(
    private val onClicked: (ProgressHistoryPoint) -> Unit
) : RecyclerView.Adapter<BookPositionAdapter.PositionVH>() {

    private val items = mutableListOf<ProgressHistoryPoint>()

    fun submitList(newItems: List<ProgressHistoryPoint>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PositionVH {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * density).toInt(), (11 * density).toInt(), (14 * density).toInt(), (11 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.parseColor("#240E1526"))
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#33B0BEC5"))
            }
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        val tvTitle = TextView(ctx).apply {
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F1F5F9"))
        }
        val tvMeta = TextView(ctx).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#E5C07B"))
        }
        val tvQuote = TextView(ctx).apply {
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#94A3B8"))
        }
        card.addView(tvTitle)
        card.addView(tvMeta)
        card.addView(tvQuote)
        return PositionVH(card, tvTitle, tvMeta, tvQuote)
    }

    override fun onBindViewHolder(holder: PositionVH, position: Int) {
        val pt = items[position]
        val pct = if (pt.progress > 0) pt.progress else if (pt.totalChars > 0) {
            ((pt.charOffset.toDouble() * 100.0) / pt.totalChars.toDouble()).toInt().coerceIn(0, 100)
        } else 0
        val pageStr = if (pt.page > 0) " · стр. ${pt.page + 1}" else ""
        holder.tvTitle.text = "$pct%$pageStr"

        val reasonLabel = when (pt.reason) {
            "jump" -> "до перехода"
            "before_cloud" -> "до облака"
            "cloud_skipped" -> "пропущено из облака"
            else -> "сессия чтения"
        }
        val dev = pt.deviceName.ifBlank { "Устройство" }
        val timeStr = if (pt.timestamp > 0L) {
            SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(pt.timestamp))
        } else ""
        holder.tvMeta.text = listOf(timeStr, dev, reasonLabel).filter { it.isNotBlank() }.joinToString(" · ")

        if (pt.anchorSnippet.isNotBlank()) {
            holder.tvQuote.visibility = View.VISIBLE
            holder.tvQuote.text = "«${pt.anchorSnippet}»"
        } else {
            holder.tvQuote.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onClicked(pt) }
    }

    class PositionVH(
        root: View,
        val tvTitle: TextView,
        val tvMeta: TextView,
        val tvQuote: TextView
    ) : RecyclerView.ViewHolder(root)
}
