/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt

/** Non-interactive child window below the editor, with blur clipped to the sheet. */
internal class SheetBackdrop(private val activity: Activity) {
    private var layer: Dialog? = null
    private var requested = Rect()
    private var applied: Rect? = null
    private var started = false

    fun start() {
        started = true
        sync()
    }

    fun stop() {
        started = false
        removeLayer()
    }

    fun update(bounds: Rect) {
        requested = Rect(bounds)
        sync()
    }

    private fun sync() {
        if (!started || activity.isFinishing || requested.isEmpty) {
            removeLayer()
            return
        }
        if (requested == applied) return
        val token = activity.window.decorView.windowToken ?: return
        val existing = layer
        if (existing != null) {
            existing.window?.let { window ->
                window.attributes = window.attributes.apply { place(requested) }
            }
        } else {
            val density = activity.resources.displayMetrics.density
            val backdrop = Dialog(activity, R.style.PrismBackdropTheme)
            val window = backdrop.window ?: return
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setWindowAnimations(0)
            val radius = 28f * density
            window.setBackgroundDrawable(GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            })
            window.attributes = window.attributes.apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA
                this.token = token
                gravity = Gravity.TOP or Gravity.LEFT
                flags = flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                fitInsetsTypes = 0
                place(requested)
            }
            backdrop.setContentView(View(activity))
            try {
                backdrop.show()
            } catch (error: WindowManager.BadTokenException) {
                Log.w("Prism2", "Cannot attach sheet backdrop", error)
                return
            }
            window.setBackgroundBlurRadius((64f * density).roundToInt())
            layer = backdrop
        }
        applied = Rect(requested)
    }

    private fun WindowManager.LayoutParams.place(bounds: Rect) {
        x = bounds.left
        y = bounds.top
        width = bounds.width()
        height = bounds.height()
    }

    private fun removeLayer() {
        layer?.dismiss()
        layer = null
        applied = null
    }
}
