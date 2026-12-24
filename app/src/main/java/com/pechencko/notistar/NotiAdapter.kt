package com.pechencko.notistar

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

sealed interface Row {
    val id: String
    val clearable: Boolean
    val keys: List<String>
}

data class CardRow(val item: NotiItem, val grouped: Boolean) : Row {
    override val id: String get() = "c:" + item.key
    override val clearable: Boolean get() = item.clearable
    override val keys: List<String> get() = if (item.clearable) listOf(item.key) else emptyList()
}

data class StackRow(
    val pkg: String,
    val top: NotiItem,
    val count: Int,
    override val keys: List<String>
) : Row {
    override val id: String get() = "s:$pkg"
    override val clearable: Boolean get() = keys.isNotEmpty()
}

data class HeaderRow(val pkg: String, val appName: String, val count: Int) : Row {
    override val id: String get() = "h:$pkg"
    override val clearable: Boolean get() = false
    override val keys: List<String> get() = emptyList()
}

class NotiAdapter(
    private val onOpen: (NotiItem) -> Unit,
    private val onExpand: (String) -> Unit,
    private val onCollapse: (String) -> Unit
) : ListAdapter<Row, NotiAdapter.VH>(DIFF) {

    class VH(v: View) : RecyclerView.ViewHolder(v)

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    }

    fun rowAt(pos: Int): Row = getItem(pos)

    fun submit(rows: List<Row>) {
        submitList(rows)
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is CardRow -> 0
        is StackRow -> 1
        is HeaderRow -> 2
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = when (viewType) {
            0 -> R.layout.item_card
            1 -> R.layout.item_stack
            else -> R.layout.item_header
        }
        return VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val v = holder.itemView
        when (val row = getItem(position)) {
            is CardRow -> {
                bindCard(v, row.item, 0)
                v.setOnClickListener { onOpen(row.item) }
            }
            is StackRow -> {
                val front = v.findViewById<View>(R.id.front)
                bindCard(front, row.top, row.count)
                v.findViewById<View>(R.id.peek2).visibility = if (row.count > 2) View.VISIBLE else View.GONE
                v.setOnClickListener { onExpand(row.pkg) }
            }
            is HeaderRow -> {
                v.findViewById<TextView>(R.id.headerTitle).text = row.appName + " · " + row.count
                v.findViewById<View>(R.id.collapse).setOnClickListener { onCollapse(row.pkg) }
            }
        }
    }

    private fun bindCard(v: View, item: NotiItem, count: Int) {
        val ctx = v.context
        v.findViewById<ImageView>(R.id.icon).setImageDrawable(item.iconDrawable(ctx))
        v.findViewById<TextView>(R.id.appName).text = item.appName
        v.findViewById<TextView>(R.id.time).text = fmtTime(item.time)

        val title = v.findViewById<TextView>(R.id.title)
        title.text = item.title
        title.visibility = if (item.title.isEmpty()) View.GONE else View.VISIBLE

        val body = v.findViewById<TextView>(R.id.body)
        body.text = item.text
        body.visibility = if (item.text.isEmpty()) View.GONE else View.VISIBLE

        val pic = v.findViewById<ImageView>(R.id.picture)
        val bmp = item.picture
        val pIcon = item.pictureIcon
        if (bmp != null) {
            pic.setImageBitmap(bmp)
            pic.visibility = View.VISIBLE
        } else if (pIcon != null) {
            val d = try {
                pIcon.loadDrawable(ctx)
            } catch (e: Exception) {
                null
            }
            if (d != null) {
                pic.setImageDrawable(d)
                pic.visibility = View.VISIBLE
            } else {
                pic.visibility = View.GONE
            }
        } else {
            pic.visibility = View.GONE
        }

        val badge = v.findViewById<TextView>(R.id.badge)
        if (count > 1) {
            badge.text = "+" + (count - 1)
            badge.visibility = View.VISIBLE
        } else {
            badge.visibility = View.GONE
        }
    }
}
