package com.evgenykon.blackhole

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

sealed class DrawerItem {
    data class Header(val title: String) : DrawerItem()
    data class App(val entry: AppEntry) : DrawerItem()
}

class AppListAdapter(
    private val repo: AppRepository,
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<DrawerItem>(256)
    private val placeholder: GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 10f
        setColor(Color.parseColor("#14FFFFFF"))
        setStroke(1, Color.parseColor("#33C9A227"))
    }

    fun submit(newItems: List<DrawerItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is DrawerItem.Header) TYPE_HEADER else TYPE_APP

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(inflater.inflate(R.layout.row_group, parent, false))
        } else {
            AppHolder(inflater.inflate(R.layout.row_app, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is DrawerItem.Header -> (holder as HeaderHolder).title.text = item.title
            is DrawerItem.App -> (holder as AppHolder).bind(item.entry)
        }
    }

    private inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.groupTitle)
    }

    private inner class AppHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.icon)
        private val label: TextView = view.findViewById(R.id.label)

        init {
            view.setOnClickListener {
                val entry = view.tag as? AppEntry ?: return@setOnClickListener
                onClick(entry)
            }
            view.setOnLongClickListener {
                val entry = view.tag as? AppEntry ?: return@setOnLongClickListener false
                onLongClick(entry)
                true
            }
        }

        fun bind(entry: AppEntry) {
            itemView.tag = entry
            label.text = entry.label
            icon.setImageDrawable(placeholder)
            val key = entry.packageName + "/" + entry.activityName
            repo.requestIcon(entry) { bitmap ->
                // Holder мог быть переиспользован под другое приложение.
                if (itemView.tag == entry) {
                    icon.setImageBitmap(bitmap)
                }
            }
            if (itemView.tag != entry) return
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_APP = 1
    }
}
