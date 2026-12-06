package com.evgenykon.blackhole

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

sealed class DrawerItem {
    data class Header(val title: String) : DrawerItem()
    data class App(val entry: AppEntry) : DrawerItem()
    data class AddCategory(val title: String) : DrawerItem()
}

class AppListAdapter(
    private val repo: AppRepository,
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit,
    private val onAddCategory: () -> Unit,
    private val onDeleteGroup: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<DrawerItem>(256)
    private val selectionBackground: GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 12f
        setColor(Color.parseColor("#1FC9A227"))
        setStroke(2, Color.parseColor("#FFC9A227"))
    }

    private val placeholder: GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 10f
        setColor(Color.parseColor("#14FFFFFF"))
        setStroke(1, Color.parseColor("#33C9A227"))
    }

    /** Запуск перетаскивания по ручке (задаёт редактор). */
    var dragStarter: ((RecyclerView.ViewHolder) -> Unit)? = null

    var editMode = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    /** Ключ выделенного приложения (package/activity) в режиме редактирования. */
    var selectedKey: String? = null
        private set

    /** Нажали «Вставить» у категории. */
    var onInsert: ((String) -> Unit)? = null

    fun select(key: String?) {
        selectedKey = key
        notifyDataSetChanged()
    }

    private fun keyOf(entry: AppEntry) = entry.packageName + "/" + entry.activityName

    fun submit(newItems: List<DrawerItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun isHeader(position: Int): Boolean = items.getOrNull(position) is DrawerItem.Header

    fun isApp(position: Int): Boolean = items.getOrNull(position) is DrawerItem.App

    fun itemAt(position: Int): DrawerItem? = items.getOrNull(position)

    /** Группа, в которую попадёт элемент на позиции: ближайший заголовок выше. */
    fun groupAt(position: Int): String? {
        for (i in position downTo 0) {
            val item = items.getOrNull(i)
            if (item is DrawerItem.Header) return item.title
        }
        return null
    }

    fun moveItem(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices) return false
        val moving = items[from] as? DrawerItem.App ?: return false
        // бросаем на заголовок — встаём сразу под ним
        var insert = if (items[to] is DrawerItem.Header) to + 1 else to
        if (insert == from) return false
        items.removeAt(from)
        val adjusted = if (insert > from) insert - 1 else insert
        items.add(adjusted.coerceIn(0, items.size), moving)
        notifyItemMoved(from, adjusted)
        return true
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is DrawerItem.Header -> TYPE_HEADER
        is DrawerItem.App -> TYPE_APP
        is DrawerItem.AddCategory -> TYPE_ADD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.row_group, parent, false))
            TYPE_ADD -> AddHolder(makeAddView(parent))
            else -> AppHolder(inflater.inflate(R.layout.row_app, parent, false))
        }
    }

    private fun makeAddView(parent: ViewGroup): TextView = TextView(parent.context).apply {
        text = "+ добавить категорию"
        setTextColor(Color.parseColor("#C9A227"))
        textSize = 12f
        gravity = Gravity.CENTER
        letterSpacing = 0.12f
        setPadding(
            0,
            (18 * resources.displayMetrics.density).toInt(),
            0,
            (18 * resources.displayMetrics.density).toInt()
        )
        layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is DrawerItem.Header -> (holder as HeaderHolder).bind(item.title)
            is DrawerItem.App -> (holder as AppHolder).bind(item.entry)
            is DrawerItem.AddCategory -> (holder as AddHolder).view.setOnClickListener { onAddCategory() }
        }
    }

    private inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.groupTitle)
        private val delete: ImageView = view.findViewById(R.id.groupDelete)
        private val insert: TextView = view.findViewById(R.id.groupInsert)

        fun bind(name: String) {
            title.text = name
            val canDelete = editMode && name != GroupStore.FALLBACK
            delete.visibility = if (canDelete) View.VISIBLE else View.GONE
            delete.setOnClickListener { if (canDelete) onDeleteGroup(name) }

            val canInsert = editMode && selectedKey != null
            insert.visibility = if (canInsert) View.VISIBLE else View.GONE
            insert.setOnClickListener { if (canInsert) onInsert?.invoke(name) }
        }
    }

    private class AddHolder(val view: View) : RecyclerView.ViewHolder(view)

    private inner class AppHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.icon)
        private val label: TextView = view.findViewById(R.id.label)
        private val handle: ImageView = view.findViewById(R.id.dragHandle)

        init {
            view.setOnClickListener {
                val entry = view.tag as? AppEntry ?: return@setOnClickListener
                if (editMode) {
                    val key = keyOf(entry)
                    select(if (selectedKey == key) null else key)
                } else {
                    onClick(entry)
                }
            }
            view.setOnLongClickListener {
                val entry = view.tag as? AppEntry ?: return@setOnLongClickListener false
                if (editMode) {
                    val key = keyOf(entry)
                    select(if (selectedKey == key) null else key)
                } else {
                    onLongClick(entry)
                }
                true
            }
        }

        fun bind(entry: AppEntry) {
            itemView.tag = entry
            itemView.background = if (editMode && selectedKey == keyOf(entry)) selectionBackground else null
            handle.visibility = if (editMode) View.VISIBLE else View.GONE
            handle.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    dragStarter?.invoke(this@AppHolder)
                    true
                } else {
                    false
                }
            }
            label.text = entry.label
            icon.setImageDrawable(placeholder)
            repo.requestIcon(entry) { bitmap ->
                if (itemView.tag == entry) icon.setImageBitmap(bitmap)
            }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_APP = 1
        private const val TYPE_ADD = 2
    }
}
