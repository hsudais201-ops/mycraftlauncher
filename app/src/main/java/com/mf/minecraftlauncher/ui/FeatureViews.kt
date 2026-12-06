package com.mf.minecraftlauncher.ui

import android.widget.Button
import android.widget.TextView
import com.mf.minecraftlauncher.core.Tone

/** Small pieces both built-in feature screens use. */
object FeatureViews {
    fun toneColor(tone: Tone): Int = when (tone) {
        Tone.GOOD -> Palette.ACCENT
        Tone.WARN -> Palette.WARNING
        Tone.BAD -> Palette.ERROR
        Tone.NEUTRAL -> Palette.TEXT
    }

    /** A small button for a card, such as Remove. */
    fun small(ui: Ui, label: String, onClick: () -> Unit): Button {
        val button = ui.button(label, onClick = onClick)
        button.textSize = 13f
        button.minHeight = ui.dp(36)
        button.minimumHeight = ui.dp(36)
        button.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
        return button
    }

    fun error(ui: Ui): TextView {
        val view = ui.text("", 13f, Palette.ERROR)
        view.visibility = android.view.View.GONE
        return view
    }
}
