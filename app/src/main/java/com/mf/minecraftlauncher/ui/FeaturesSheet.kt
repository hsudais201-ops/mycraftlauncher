package com.mf.minecraftlauncher.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import com.mf.minecraftlauncher.R
import com.mf.minecraftlauncher.core.DeleteOutcome
import com.mf.minecraftlauncher.core.FeaturesMenu
import com.mf.minecraftlauncher.core.MenuAction
import com.mf.minecraftlauncher.core.MenuRow

/**
 * The bottom sheet behind the "Features" button. It shows what [FeaturesMenu] says: "+ Add feature from store" first, then
 * every installed feature with its icon, its name and a trash icon. The sheet decides nothing itself.
 */
class FeaturesSheet(
    private val activity: Activity,
    private val ui: Ui,
    private val menu: FeaturesMenu,
    private val icons: FeatureIcons,
    private val onAction: (MenuAction) -> Unit
) {
    private var dialog: Dialog? = null
    private var adapter: RowsAdapter? = null

    fun show() {
        if (activity.isFinishing || dialog?.isShowing == true) return
        val sheet = Dialog(activity)
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        sheet.setContentView(buildContent())
        sheet.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.BOTTOM)
            window.setWindowAnimations(R.style.SheetAnimation)
        }
        sheet.setOnDismissListener {
            dialog = null
            adapter = null
        }
        dialog = sheet
        sheet.show()
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    /** The icons arrived or the list changed: draw the rows again. */
    fun refresh() {
        adapter?.setRows(menu.rows())
    }

    private fun buildContent(): View {
        val background = GradientDrawable()
        background.setColor(Palette.CARD)
        val radius = ui.dp(22).toFloat()
        background.cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)

        val column = ui.vertical()
        column.background = background
        column.setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(12))

        val handle = View(activity)
        val handleShape = GradientDrawable()
        handleShape.setColor(Palette.BUTTON)
        handleShape.cornerRadius = ui.dp(2).toFloat()
        handle.background = handleShape
        column.addView(handle, LinearLayout.LayoutParams(ui.dp(40), ui.dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = ui.dp(10)
        })

        val title = ui.text("Features", 18f, Palette.TEXT, bold = true)
        title.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(6))
        column.addView(title)

        val maxHeight = (activity.resources.displayMetrics.heightPixels * 0.55f).toInt()
        val list = MaxHeightListView(activity, maxHeight)
        list.divider = ColorDrawable(Palette.BUTTON)
        list.dividerHeight = 1
        list.isVerticalScrollBarEnabled = false
        val rowsAdapter = RowsAdapter(menu.rows())
        adapter = rowsAdapter
        list.adapter = rowsAdapter
        list.setOnItemClickListener { _, _, position, _ ->
            val row = rowsAdapter.getItem(position)
            dismiss()
            onAction(menu.tap(row))
        }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return column
    }

    // ---- deleting ---------------------------------------------------------------------------------------------------

    private fun askDelete(id: String) {
        menu.cannotDelete(id)?.let {
            Toast.makeText(activity, it, Toast.LENGTH_LONG).show()
            return
        }
        val question = menu.askDelete(id) ?: return
        AlertDialog.Builder(activity)
            .setTitle(question.title)
            .setMessage(question.message)
            .setNegativeButton(question.cancelLabel) { _, _ -> menu.cancelDelete() }
            .setPositiveButton(question.deleteLabel) { _, _ -> delete() }
            .setOnCancelListener { menu.cancelDelete() } // back button or a tap outside: nothing is deleted
            .show()
    }

    private fun delete() {
        when (val outcome = menu.confirmDelete()) {
            is DeleteOutcome.Removed -> Toast.makeText(activity, "${outcome.name} was deleted", Toast.LENGTH_SHORT).show()
            is DeleteOutcome.Failed -> Toast.makeText(activity, outcome.message, Toast.LENGTH_LONG).show()
            DeleteOutcome.NothingAsked -> {}
        }
        refresh()
    }

    // ---- the rows ---------------------------------------------------------------------------------------------------

    private inner class RowsAdapter(private var rows: List<MenuRow>) : BaseAdapter() {
        fun setRows(newRows: List<MenuRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): MenuRow = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (rows[position] is MenuRow.AddFromStore) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            return if (row is MenuRow.Item) itemView(row, convertView) else addView(convertView)
        }

        private fun addView(convertView: View?): View {
            if (convertView != null) return convertView
            val line = ui.row()
            line.gravity = Gravity.CENTER_VERTICAL
            line.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
            line.minimumHeight = ui.dp(60)
            val plus = ImageView(activity)
            plus.setImageResource(R.drawable.ic_plus)
            plus.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            line.addView(plus, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
            val label = ui.text(MenuRow.AddFromStore.LABEL, 16f, Palette.ACCENT, bold = true)
            label.setPadding(ui.dp(12), 0, 0, 0)
            line.addView(label)
            return line
        }

        private fun itemView(row: MenuRow.Item, convertView: View?): View {
            val holder = (convertView?.tag as? ItemHolder) ?: createItem()
            val feature = row.installed.feature
            holder.name.text = feature.name
            holder.version.text = "Version ${feature.version}"
            holder.delete.contentDescription = "Delete ${feature.name}"
            holder.delete.setOnClickListener { askDelete(feature.id) }
            val file = row.installed.iconFile
            icons.show(holder.icon, "installed:${feature.id}:${feature.version}") { file }
            return holder.root
        }

        private fun createItem(): ItemHolder {
            val line = ui.row()
            line.gravity = Gravity.CENTER_VERTICAL
            line.setPadding(ui.dp(12), ui.dp(4), ui.dp(4), ui.dp(4))
            line.minimumHeight = ui.dp(64)

            val icon = ImageView(activity)
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            line.addView(icon, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))

            val texts = ui.vertical()
            texts.setPadding(ui.dp(12), 0, ui.dp(8), 0)
            val name = ui.text("", 16f, Palette.TEXT, bold = true)
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            val version = ui.text("", 12f, Palette.MUTED)
            texts.addView(name)
            texts.addView(version)
            line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val delete = ImageButton(activity)
            delete.setImageResource(R.drawable.ic_trash)
            delete.setBackgroundColor(Color.TRANSPARENT)
            delete.isFocusable = false
            delete.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
            line.addView(delete, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))

            val holder = ItemHolder(line, icon, name, version, delete)
            line.tag = holder
            return holder
        }
    }

    /** A list as tall as its rows, but never taller than [maxHeightPx]: it scrolls beyond that and shrinks when rows go. */
    private class MaxHeightListView(context: android.content.Context, private val maxHeightPx: Int) : ListView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST))
        }
    }

    private class ItemHolder(
        val root: View,
        val icon: ImageView,
        val name: android.widget.TextView,
        val version: android.widget.TextView,
        val delete: ImageButton
    )
}
