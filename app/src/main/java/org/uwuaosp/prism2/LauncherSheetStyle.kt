/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import androidx.core.graphics.ColorUtils

internal data class LauncherSheetStyle(val blurColor: Int?, val fallbackColor: Int?) {
    companion object {
        private const val PACKAGE = "com.android.launcher3"

        fun read(context: Context): LauncherSheetStyle {
            val launcher = try {
                context.packageManager.getResourcesForApplication(PACKAGE)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            fun color(resources: Resources?, name: String, namespace: String): Int? {
                if (resources == null) return null
                val id = resources.getIdentifier(name, "color", namespace)
                return if (id == 0) null else resources.getColor(id, null)
            }
            val system = Resources.getSystem()
            // Same source-over order as Launcher3 BlurBackgroundHelper.getBlurPanelColor().
            val foreground = color(launcher, "blur_shade_panel_fg", PACKAGE)
                ?: color(system, "shade_panel_fg", "android")
            val background = color(launcher, "blur_shade_panel_bg", PACKAGE)
                ?: color(system, "shade_panel_bg", "android")
            val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val fallback = color(launcher, "blur_shade_panel_fallback", PACKAGE)
                ?: context.getColor(
                    if (dark) android.R.color.system_accent2_800 else android.R.color.system_accent2_200
                )
            val tint = if (foreground != null && background != null) {
                ColorUtils.compositeColors(foreground, background)
            } else null
            return LauncherSheetStyle(tint, fallback)
        }
    }
}
