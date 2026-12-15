package io.github.mooncam.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Advisory JPEG quality only, compared within one explicitly selected short sequence. */
internal object MoonBurstQuality {
    const val EDGE = 96
    const val MIN = 2
    const val MAX = 8
    private const val MAX_SPAN_MS = 8_000L
    data class Frame(val whenMs: Long, val width: Int, val height: Int, val luma: IntArray, val offsetMinutes: Int? = null)
    enum class Reason { DIFFERENT_SERIES, NOT_ENOUGH_DETAIL, NO_CLEAR_WINNER }
    sealed interface Result {
        data class Suggest(val index: Int) : Result
        data class Decline(val reason: Reason) : Result
    }
    private data class Reading(val sharpness: Double, val clipped: Double, val contrast: Double,
                               val grid: DoubleArray, val average: Double)

    fun choose(frames: List<Frame>): Result {
        if (frames.size !in MIN..MAX || frames.any { f ->
                f.whenMs <= 0 || f.width < EDGE || f.height < EDGE ||
                    f.luma.size != EDGE * EDGE || f.luma.any { it !in 0..255 }
            }) return Result.Decline(Reason.DIFFERENT_SERIES)
        val first = frames.first()
        if (frames.any { it.width != first.width || it.height != first.height || it.offsetMinutes != first.offsetMinutes } ||
            frames.maxOf { it.whenMs } - frames.minOf { it.whenMs } > MAX_SPAN_MS)
            return Result.Decline(Reason.DIFFERENT_SERIES)
        val readings = frames.map(::read)
        if (readings.any { it.contrast < 13 || it.sharpness < 0.8 || it.clipped > 0.55 })
            return Result.Decline(Reason.NOT_ENOUGH_DETAIL)
        for (i in readings.indices) for (j in 0 until i) {
            val a = readings[i]
            val b = readings[j]
            val meanDifference = a.grid.indices.sumOf { k ->
                abs((a.grid[k] - a.average) - (b.grid[k] - b.average))
            } / a.grid.size
            if (meanDifference > 18.0 || abs(a.average - b.average) > 44.0)
                return Result.Decline(Reason.DIFFERENT_SERIES)
        }

        // A candidate wins only if visibly sharper than ALL peers, or substantially less
        // clipped than ALL peers with comparable sharpness. Conflicting trade-offs abstain.
        val winner = readings.indices.filter { i -> readings.indices.all { j ->
            if (j == i) true else {
                val a = readings[i]
                val b = readings[j]
                (a.sharpness > b.sharpness * 1.25 && a.sharpness - b.sharpness >= 0.9 &&
                    a.clipped <= b.clipped + 0.035) ||
                    (b.clipped - a.clipped >= 0.12 && a.sharpness >= b.sharpness * 0.90)
            }
        } }.singleOrNull() ?: return Result.Decline(Reason.NO_CLEAR_WINNER)
        return Result.Suggest(winner)
    }

    private fun read(f: Frame): Reading {
        val p = f.luma
        val average = p.average()
        val contrast = sqrt(p.sumOf { (it - average) * (it - average) } / p.size)
        // From an equally scaled preview, measure second derivatives only in central 75%.
        // Cap high-spike pixels to limit grain and single hot-pixel effects.
        var edges = 0.0
        var edgeCount = 0
        var clipping = 0
        for (y in EDGE / 8 until 7 * EDGE / 8) for (x in EDGE / 8 until 7 * EDGE / 8) {
            val i = y * EDGE + x
            val dy = abs(2 * p[i] - p[i - EDGE] - p[i + EDGE])
            val dx = abs(2 * p[i] - p[i - 1] - p[i + 1])
            edges += (dx + dy).coerceAtMost(100)
            if (p[i] <= 5 || p[i] >= 250) clipping++
            edgeCount++
        }
        val grid = DoubleArray(36) { j ->
            val block = EDGE / 6
            val by = j / 6 * block
            val bx = j % 6 * block
            var sum = 0
            for (y in by until by + block) for (x in bx until bx + block) sum += p[y * EDGE + x]
            sum.toDouble() / (block * block)
        }
        return Reading(edges / max(1, edgeCount), clipping.toDouble() / max(1, edgeCount), contrast, grid, average)
    }
}
