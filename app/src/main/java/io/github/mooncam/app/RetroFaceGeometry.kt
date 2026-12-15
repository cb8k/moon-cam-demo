package io.github.mooncam.app

import kotlin.math.roundToInt

/** Shared coordinates for the physical face, live aperture and CameraX crop. */
internal object RetroFaceGeometry {
    data class Slot(val x: Int, val y: Int, val w: Int, val h: Int) {
        val bottom get() = y + h
        val right get() = x + w
        val centerX get() = x + w / 2
    }
    data class Face(val head: Slot, val window: Slot, val recipe: Slot, val mode: Slot,
        val shutter: Slot, val dial: Slot, val tray: Slot)
    fun compactPortrait(screenHeightDp: Int, landscape: Boolean) =
        !landscape && screenHeightDp in 1..590

    fun controlReserveDp(landscapeRail: Boolean, compactPortrait: Boolean) =
        if (landscapeRail) 58 else if (compactPortrait) 164 else 212

    fun backplateWindow(area: Slot, landscape: Boolean, aspect: Float): Slot? {
        if (area.w <= 0 || area.h <= 0 || !aspect.isFinite() || aspect <= 0f) return null
        val ratio = if (landscape) aspect else 1f / aspect
        val w = minOf(area.w, (area.h * ratio).roundToInt()).coerceAtLeast(1)
        val h = minOf(area.h, (w / ratio).roundToInt()).coerceAtLeast(1)
        return Slot(area.x + (area.w - w) / 2,
            area.y + (area.h - h) / if (landscape) 2 else 8, w, h)
    }
    fun create(width: Int, height: Int, density: Float, left: Int, top: Int, right: Int,
        bottom: Int, video: Boolean, stillProportion: Float = 0f): Face {
        val w = (width - left - right).coerceAtLeast(1)
        val h = (height - top - bottom).coerceAtLeast(1)
        val sideBySide = w > h * 1.12f
        val unit = density * (h / (density * if (sideBySide) 315f else 640f)).coerceIn(.48f, 1.08f)
        fun d(value: Int) = (value * unit).roundToInt().coerceAtLeast(1)
        val margin = (w * .05f).roundToInt().coerceAtLeast(1)
        val header = Slot(left, top + d(3), w, d(44))
        val base = top + h - d(13)
        val landscape = w > h * 1.12f
        val ratio = if (video) 9f / 16f else if (stillProportion > 0f)
            (if (landscape) stillProportion else 1f / stillProportion).coerceIn(.50f, 1.80f)
            else 7f / 8f
        val winTop = header.bottom + d(10)
        if (sideBySide) {
            val panel = minOf((w * .44f).roundToInt(), d(365)).coerceAtLeast(1)
            val px = left + w - margin - panel
            val available = (base - winTop - d(8)).coerceAtLeast(1)
            val winW = minOf((px - left - margin - d(24)).coerceAtLeast(1), (available * ratio).roundToInt()).coerceAtLeast(1)
            val winH = (winW / ratio).roundToInt().coerceIn(1, available)
            val window = Slot(left + (px - left - winW) / 2, winTop + (available - winH) / 2, winW, winH)
            val dial = Slot(px, base - d(38), panel, d(38))
            val size = minOf(d(70), (panel * .30f).roundToInt()).coerceAtLeast(1)
            val shutter = Slot(px + (panel - size) / 2, dial.y - d(10) - size, size, size)
            val mode = Slot(px, shutter.y - d(10) - d(38), panel, d(38))
            val recipe = Slot(px, mode.y - d(8) - d(35), panel, d(35))
            return Face(header, window, recipe, mode, shutter, dial,
                Slot(px, winTop, panel, (base - winTop).coerceAtLeast(1)))
        }
        val x = left + margin
        val inner = (w - margin * 2).coerceAtLeast(1)
        val dial = Slot(x, base - d(39), inner, d(39))
        val size = minOf(d(78), (inner * .32f).roundToInt()).coerceAtLeast(1)
        val shutter = Slot(left + (w - size) / 2, dial.y - d(14) - size, size, size)
        val mode = Slot(x + d(7), shutter.y - d(13) - d(39), (inner - d(14)).coerceAtLeast(1), d(39))
        val recipe = Slot(x, mode.y - d(6) - d(36), inner, d(36))
        val available = (recipe.y - d(11) - winTop).coerceAtLeast(1)
        val winW = minOf((w * .88f).roundToInt(), (available * ratio).roundToInt()).coerceAtLeast(1)
        val winH = (winW / ratio).roundToInt().coerceIn(1, available)
        // Keep the top plate and aperture visually close; leave room below for the controls.
        val aperture = Slot(left + (w - winW) / 2, winTop + ((available - winH) * .25f).roundToInt(), winW, winH)
        // On short phones the expanded drawer can cover a sliver of the
        // glass instead of compressing the recipe cards or hiding Apply.
        val trayY = minOf(aperture.bottom + d(10), base - (185f * density).roundToInt())
            .coerceAtLeast(header.bottom + d(8))
        return Face(header, aperture, recipe, mode, shutter, dial,
            Slot(x - d(4), trayY, inner + d(8), (base - trayY).coerceAtLeast(1)))
    }
}
