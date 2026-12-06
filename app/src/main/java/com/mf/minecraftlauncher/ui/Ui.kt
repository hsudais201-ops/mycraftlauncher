package com.mf.minecraftlauncher.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** The colours of the launcher screen. */
object Palette {
    val BACKGROUND: Int = Color.parseColor("#101712")
    val CARD: Int = Color.parseColor("#1A241D")
    val TEXT: Int = Color.parseColor("#E6EDE8")
    val MUTED: Int = Color.parseColor("#9AA89F")
    val ACCENT: Int = Color.parseColor("#A7F070")
    val ON_ACCENT: Int = Color.parseColor("#0B1A05")
    val WARNING: Int = Color.parseColor("#FFC857")
    val ERROR: Int = Color.parseColor("#FF8A80")
    val BUTTON: Int = Color.parseColor("#2A382E")
}

/** Small helpers that build the views of the launcher screen in code. */
class Ui(private val context: Context) {
    private val density = context.resources.displayMetrics.density

    fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    fun text(content: String, sizeSp: Float = 14f, color: Int = Palette.TEXT, bold: Boolean = false): TextView {
        val view = TextView(context)
        view.text = content
        view.setTextColor(color)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) view.setTypeface(view.typeface, Typeface.BOLD)
        return view
    }

    fun space(heightDp: Int): View {
        val view = View(context)
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
        return view
    }

    fun vertical(): LinearLayout {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.VERTICAL
        return layout
    }

    fun row(): LinearLayout {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.HORIZONTAL
        return layout
    }

    /** A rounded panel with the given [children] stacked inside. */
    fun card(vararg children: View): LinearLayout {
        val card = vertical()
        val background = GradientDrawable()
        background.setColor(Palette.CARD)
        background.cornerRadius = dp(14).toFloat()
        card.background = background
        card.setPadding(dp(14), dp(12), dp(14), dp(14))
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.bottomMargin = dp(12)
        card.layoutParams = params
        for (child in children) card.addView(child)
        return card
    }

    fun button(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val button = Button(context)
        button.text = label
        button.isAllCaps = false
        button.setTextColor(if (primary) Palette.ON_ACCENT else Palette.TEXT)
        val background = GradientDrawable()
        background.setColor(if (primary) Palette.ACCENT else Palette.BUTTON)
        background.cornerRadius = dp(10).toFloat()
        button.background = background
        button.setPadding(dp(14), dp(10), dp(14), dp(10))
        button.minHeight = dp(44)
        button.setOnClickListener { onClick() }
        return button
    }

    /** A text field for one line. [maxLength] of 0 means no limit. */
    fun input(hint: String, maxLength: Int = 0, singleLine: Boolean = true): EditText {
        val field = EditText(context)
        field.hint = hint
        field.setHintTextColor(Palette.MUTED)
        field.setTextColor(Palette.TEXT)
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.isSingleLine = singleLine
        if (maxLength > 0) field.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(maxLength))
        return field
    }

    /** A slider for whole numbers from [min] to [max] in steps of [step]; [onChange] gets the value. */
    fun slider(min: Int, max: Int, step: Int, value: Int, onChange: (Int) -> Unit): SeekBar {
        val bar = SeekBar(context)
        bar.max = ((max - min) / step).coerceAtLeast(0)
        bar.progress = ((value - min) / step).coerceIn(0, bar.max)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                onChange((min + progress * step).coerceAtMost(max))
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}

            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        return bar
    }
}
