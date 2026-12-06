package com.evgenykon.blackhole

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * Выбор приложений для быстрой сетки: список в стиле основного drawer'а,
 * слева чекбоксы, не больше [limit] отмеченных. Порядок отметки сохраняется.
 */
class QuickGridPicker(
    private val context: Context,
    private val apps: List<AppEntry>,
    private val repository: AppRepository,
    private val preselected: List<String>,
    private val limit: Int,
    private val title: String = "БЫСТРЫЙ ДОСТУП",
    private val onDone: (List<AppEntry>) -> Unit
) {

    private val selected = LinkedHashSet<String>()
    private val checked = HashMap<String, Boolean>()

    private lateinit var counter: TextView
    private lateinit var adapter: PickerAdapter

    private fun key(entry: AppEntry) = entry.packageName + "/" + entry.activityName

    fun show() {
        val valid = apps.map { key(it) }.toHashSet()
        selected.addAll(preselected.filter { it in valid })
        apps.forEach { checked[key(it)] = selected.contains(key(it)) }

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_quick_picker)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val metrics = context.resources.displayMetrics
            val height = (metrics.heightPixels * 0.74f).toInt()
            val width = metrics.widthPixels - (32 * metrics.density).toInt()
            setLayout(width, height)
            setGravity(android.view.Gravity.CENTER)
            setDimAmount(0.6f)
        }

        counter = dialog.findViewById(R.id.pickerCounter)
        dialog.findViewById<TextView>(R.id.pickerTitle).text = title
        val list = dialog.findViewById<ListView>(R.id.pickerList)
        adapter = PickerAdapter(dialog.context)
        list.adapter = adapter

        updateCounter()

        list.setOnItemClickListener { _, _, position, _ -> toggle(apps[position]) }

        dialog.findViewById<View>(R.id.pickerCancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.pickerDone).setOnClickListener {
            val result = selected.mapNotNull { k -> apps.firstOrNull { key(it) == k } }
            dialog.dismiss()
            onDone(result)
        }
        dialog.show()
    }

    private fun toggle(entry: AppEntry) {
        val k = key(entry)
        if (checked[k] == true) {
            checked[k] = false
            selected.remove(k)
        } else {
            if (selected.size >= limit) {
                Toast.makeText(
                    context,
                    "Можно выбрать не больше $limit приложений",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            checked[k] = true
            selected.add(k)
        }
        updateCounter()
        adapter.notifyDataSetChanged()
    }

    private fun updateCounter() {
        counter.text = if (limit >= Int.MAX_VALUE) "${selected.size}" else "${selected.size}/$limit"
    }

    private inner class PickerAdapter(private val ctx: Context) : BaseAdapter() {
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): Any = apps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: android.view.LayoutInflater.from(ctx).inflate(R.layout.row_picker, parent, false)
            val entry = apps[position]
            val k = key(entry)

            view.findViewById<TextView>(R.id.pickerLabel).text = entry.label
            val check = view.findViewById<CheckBox>(R.id.pickerCheck)
            check.isChecked = checked[k] == true
            check.isEnabled = check.isChecked || selected.size < limit

            val icon = view.findViewById<ImageView>(R.id.pickerIcon)
            icon.setImageDrawable(null)
            repository.requestIcon(entry) { bitmap ->
                if (apps.getOrNull(position) == entry) icon.setImageBitmap(bitmap)
            }
            return view
        }
    }
}
