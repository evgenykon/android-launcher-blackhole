package com.evgenykon.blackhole

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.Collator
import java.util.Locale

/**
 * Отдельное окно редактирования списка приложений: drag&drop между категориями,
 * удаление категорий, добавление новых (пустых). Работает со своей копией
 * RecyclerView, поэтому конфликтов с ViewPager2 больше нет.
 */
class DrawerEditorDialog(
    private val activity: Activity,
    private val repo: AppRepository,
    private val store: GroupStore,
    private val allApps: List<AppEntry>,
    private val onChanged: () -> Unit
) {

    private lateinit var dialog: Dialog
    private lateinit var list: RecyclerView
    private lateinit var adapter: AppListAdapter

    private fun key(entry: AppEntry) = entry.packageName + "/" + entry.activityName

    fun show() {
        dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_drawer_editor)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val metrics = activity.resources.displayMetrics
            setLayout(
                metrics.widthPixels - (24 * metrics.density).toInt(),
                (metrics.heightPixels * 0.9f).toInt()
            )
            setGravity(Gravity.CENTER)
        }

        list = dialog.findViewById(R.id.editorList)
        adapter = AppListAdapter(
            repo,
            onClick = { },
            onLongClick = { },
            onAddCategory = { addCategoryDialog() },
            onDeleteGroup = { name -> confirmDelete(name) }
        )
        adapter.editMode = true

        val manager = GridLayoutManager(activity, 2)
        manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (adapter.isHeader(position) || !adapter.isApp(position)) 2 else 1
        }
        list.layoutManager = manager
        list.adapter = adapter
        list.setHasFixedSize(false)

        adapter.onInsert = { group ->
            val key = adapter.selectedKey
            if (key != null) {
                store.assign(key, group)
                adapter.select(null)
                rebuild()
            }
        }
        attachDrag()
        rebuild()

        dialog.findViewById<View>(R.id.editorDone).setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { onChanged() }
        dialog.show()
    }

    private fun buildItems(): List<DrawerItem> {
        val buckets = LinkedHashMap<String, MutableList<AppEntry>>()
        store.groupNames().forEach { buckets[it] = ArrayList() }
        for (app in allApps) {
            val name = store.groupOf(key(app)) ?: GroupStore.groupForCategory(app.category)
            val target = if (buckets.containsKey(name)) name else GroupStore.FALLBACK
            buckets.getValue(target).add(app)
        }
        val collator = Collator.getInstance(Locale("ru"))
        val items = ArrayList<DrawerItem>(allApps.size + buckets.size)
        for (entry in buckets) {
            entry.value.sortWith { a, b -> collator.compare(a.label, b.label) }
            items.add(DrawerItem.Header(entry.key))
            entry.value.forEach { items.add(DrawerItem.App(it)) }
        }
        items.add(DrawerItem.AddCategory("+"))
        return items
    }

    private fun rebuild() {
        adapter.submit(buildItems())
    }

    private fun attachDrag() {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
                if (adapter.isApp(vh.bindingAdapterPosition))
                    makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) else 0

            override fun isLongPressDragEnabled(): Boolean = true

            override fun onMove(
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = adapter.moveItem(
                vh.bindingAdapterPosition,
                target.bindingAdapterPosition
            )

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                val position = vh.bindingAdapterPosition
                val item = adapter.itemAt(position) as? DrawerItem.App ?: return
                val group = adapter.groupAt(position) ?: return
                store.assign(key(item.entry), group)
                adapter.select(null)
                rebuild()
            }
        }
        val helper = ItemTouchHelper(callback)
        helper.attachToRecyclerView(list)
        adapter.dragStarter = { holder -> helper.startDrag(holder) }
    }

    private fun confirmDelete(name: String) {
        AlertDialog.Builder(activity)
            .setTitle(name)
            .setMessage("Удалить категорию? Приложения вернутся в «Без категории».")
            .setPositiveButton("Удалить") { _, _ ->
                store.deleteGroup(name)
                rebuild()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addCategoryDialog() {
        val input = EditText(activity).apply {
            hint = "Название категории"
            setTextColor(Color.parseColor("#F3EFE6"))
            setHintTextColor(Color.parseColor("#8C8778"))
            setSingleLine(true)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("Новая категория")
            .setView(box)
            .setPositiveButton("Добавить") { _, _ ->
                if (store.addGroup(input.text.toString())) rebuild()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
