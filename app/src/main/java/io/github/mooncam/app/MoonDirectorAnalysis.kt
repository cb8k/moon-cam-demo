package io.github.mooncam.app

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/** Local luma-only baseline; no cloud I/O and no claim of scene/pose classification. */
internal object MoonDirectorLuma {
    enum class Signal { DARK, CLIPPED, NORMAL, UNKNOWN }

    fun classify(count: Int, shadow: Int, clip: Int, total: Long): Signal {
        if (count < 40) return Signal.UNKNOWN
        return when {
            shadow.toLong() * 100 >= count.toLong() * 82 && total < count.toLong() * 42 -> Signal.DARK
            clip.toLong() * 100 >= count.toLong() * 72 && total > count.toLong() * 208 -> Signal.CLIPPED
            else -> Signal.NORMAL
        }
    }
}

internal class MoonDirectorAnalysis(
    private val analyzePose: (ImageProxy) -> Unit = {},
    private val observeSample: (MoonDirectorLuma.Signal, Long) -> Unit = { _, _ -> },
    private val deliver: (MoonDirectorLuma.Signal) -> Unit
) : ImageAnalysis.Analyzer {
    private var sampledAt = -650L
    private var stable = MoonDirectorLuma.Signal.UNKNOWN
    private var provisional = stable
    private var repeats = 0

    override fun analyze(image: ImageProxy) {
        try {
            analyzePose(image)
            val now = SystemClock.elapsedRealtime()
            if (now - sampledAt < 650L) return
            sampledAt = now
            val signal = sample(image)
            observeSample(signal, now)
            if (signal != provisional) {
                provisional = signal
                repeats = 1
            } else repeats = (repeats + 1).coerceAtMost(3)
            if (repeats >= 2 && signal != stable) {
                stable = signal
                deliver(stable)
            }
        } finally {
            image.close()
        }
    }

    private fun sample(image: ImageProxy): MoonDirectorLuma.Signal {
        val plane = image.planes.firstOrNull() ?: return MoonDirectorLuma.Signal.UNKNOWN
        val crop = image.cropRect
        if (crop.width() < 4 || crop.height() < 4) return MoonDirectorLuma.Signal.UNKNOWN
        val pixels = plane.buffer
        val start = pixels.position().toLong()
        var count = 0
        var shadow = 0
        var clip = 0
        var total = 0L
        for (row in 0 until 18) {
            val y = crop.top + (row * 2 + 1) * crop.height() / 36
            for (col in 0 until 18) {
                val x = crop.left + (col * 2 + 1) * crop.width() / 36
                val idx = start + y.toLong() * plane.rowStride + x.toLong() * plane.pixelStride
                if (idx !in start until pixels.limit().toLong()) continue
                val value = pixels.get(idx.toInt()).toInt() and 0xff
                total += value
                count++
                if (value < 36) shadow++
                if (value > 242) clip++
            }
        }
        return MoonDirectorLuma.classify(count, shadow, clip, total)
    }
}
