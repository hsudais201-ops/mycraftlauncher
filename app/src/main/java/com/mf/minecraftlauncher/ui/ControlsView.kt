package com.mf.minecraftlauncher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.mf.minecraftlauncher.core.ControlAction
import com.mf.minecraftlauncher.core.TouchInput

/**
 * Draws the round buttons of [TouchInput] over the game and hands every finger to it. The buttons are only drawn (and
 * fingers only taken) while [shown] is true, that is after the game has put up its first picture.
 */
class ControlsView(context: Context, private val input: TouchInput) : View(context) {
    /** Called when the view gets its size, so that [TouchInput] can lay the buttons out. */
    var onSize: (width: Int, height: Int) -> Unit = { _, _ -> }

    var shown: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(150, 255, 255, 255)
    }
    private val fillIdle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(55, 255, 255, 255)
    }
    private val fillActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(140, 167, 240, 112)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(110, 255, 255, 255)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onSize(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (!shown) return
        for (control in input.controls) {
            val active = input.isActive(control)
            ring.strokeWidth = (control.radius * 0.06f).coerceAtLeast(1.5f)
            canvas.drawCircle(control.cx, control.cy, control.radius, if (active) fillActive else fillIdle)
            canvas.drawCircle(control.cx, control.cy, control.radius, ring)
            if (control.action == ControlAction.Walk) {
                canvas.drawCircle(control.cx, control.cy, control.radius * 0.35f, knob)
            } else {
                text.textSize = control.radius * if (control.label.length > 3) 0.5f else 0.62f
                val baseline = control.cy - (text.ascent() + text.descent()) / 2f
                canvas.drawText(control.label, control.cx, baseline, text)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!shown) return false
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                input.pointerDown(event.getPointerId(i), event.getX(i), event.getY(i), now)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) input.pointerMove(event.getPointerId(i), event.getX(i), event.getY(i), now)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> input.pointerUp(event.getPointerId(event.actionIndex), now)
            MotionEvent.ACTION_CANCEL -> input.cancelAll()
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) invalidate()
        return true
    }
}
