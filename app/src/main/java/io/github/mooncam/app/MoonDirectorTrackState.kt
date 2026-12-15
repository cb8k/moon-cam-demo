package io.github.mooncam.app

import kotlin.math.abs
import kotlin.math.hypot

/** Bounded single-camera session association, not biometric identity or multi-pose inference. */
internal class MoonDirectorTrackState {
    data class Detection(val x: Float, val y: Float, val size: Float, val confidence: Float)
    enum class State { OBSERVED, MISSING, AMBIGUOUS, LOST }
    data class View(val id: Long, val state: State, val detectionIndex: Int?)
    data class Frame(val seenAtMs: Long, val tracks: List<View>, val selected: View?)
    private data class Track(val id: Long, var detection: Detection, var time: Long,
                             var vx: Float = 0f, var vy: Float = 0f)
    private data class Match(val indexes: IntArray, val cost: Float)
    private val tracks = mutableListOf<Track>()
    private var nextId = 1L // never reuse an ID after reset/expiry.
    private var previousAt = -1L
    private var selectedId: Long? = null
    private var last: Frame? = null

    /** Call on one serial executor; resets on camera, orientation, template, or coordinate-space change. */
    fun reset() {
        tracks.clear()
        previousAt = -1L
        last = null
        selectedId = null
    }

    /** Explicit subject lock. A disappeared selection is never replaced automatically. */
    fun select(id: Long): Boolean {
        if (last?.tracks?.none { it.id == id && it.state == State.OBSERVED } != false) return false
        selectedId = id
        return true
    }
    fun clearSelection() { selectedId = null }

    /** null is a rejected/stale frame, not evidence that the subject disappeared. */
    fun update(timestampMs: Long, detections: List<Detection>): Frame? {
        if (timestampMs < 0 || timestampMs <= previousAt || detections.size > LIMIT) return null
        previousAt = timestampMs
        tracks.removeAll { timestampMs - it.time > RETAIN_MS }
        val candidates = detections.indices.filter { valid(detections[it]) }
        val costs = Array(tracks.size) { ti ->
            FloatArray(candidates.size) { di -> cost(tracks[ti], detections[candidates[di]], timestampMs) }
        }
        val possible = mutableListOf<Match>()
        val scratch = IntArray(tracks.size)
        fun enumerate(track: Int, used: Int, score: Float) {
            if (track == tracks.size) {
                possible += Match(scratch.copyOf(),score)
                return
            }
            scratch[track] = -1
            enumerate(track+1,used,score+MISSING_COST)
            for (i in candidates.indices) {
                val bit=1 shl i
                if (used and bit != 0 || !costs[track][i].isFinite()) continue
                scratch[track]=i
                enumerate(track+1,used or bit,score+costs[track][i])
            }
        }
        enumerate(0,0,0f)
        val best=possible.minBy { it.cost }
        val tied=possible.filter { it.cost <= best.cost + AMBIGUITY_MARGIN }
        val claimed=BooleanArray(candidates.size)
        val views=mutableListOf<View>()
        tracks.forEachIndexed { ti,tr ->
            val assigned=best.indexes[ti]
            if (tied.any { it.indexes[ti] != assigned }) {
                for (i in candidates.indices) if (costs[ti][i].isFinite()) claimed[i]=true
                views+=View(tr.id,State.AMBIGUOUS,null)
            } else if (assigned < 0) {
                // Never make an unmatched track's plausible observation into a new identity.
                for (i in candidates.indices) if (costs[ti][i].isFinite()) claimed[i]=true
                views+=View(tr.id,State.MISSING,null)
            } else {
                claimed[assigned]=true
                val at=candidates[assigned]
                val observation=detections[at]
                val dt=(timestampMs-tr.time).coerceAtLeast(1).toFloat()
                // Predict motion with bounded, smoothed velocity; no biometric embedding.
                tr.vx=(.35f*tr.vx+.65f*((observation.x-tr.detection.x)/dt)).coerceIn(-.002f,.002f)
                tr.vy=(.35f*tr.vy+.65f*((observation.y-tr.detection.y)/dt)).coerceIn(-.002f,.002f)
                tr.detection=observation
                tr.time=timestampMs
                views+=View(tr.id,State.OBSERVED,at)
            }
        }
        for (i in candidates.indices) {
            if (tracks.size == LIMIT) break
            if (claimed[i]) continue
            val original=candidates[i]
            val d=detections[original]
            // Indistinguishable simultaneous detections are not two proven subjects.
            if (candidates.any { other ->
                    other != original && hypot(d.x-detections[other].x,d.y-detections[other].y) < .035f &&
                        abs(d.size-detections[other].size) < .055f
                }) continue
            val tr=Track(nextId++,d,timestampMs)
            tracks+=tr
            views+=View(tr.id,State.OBSERVED,original)
        }
        val result=Frame(timestampMs, views.toList(), selectedId?.let { id ->
            views.firstOrNull { it.id == id } ?: View(id,State.LOST,null)
        })
        last=result
        return result
    }

    private fun valid(d: Detection) =
        d.x in 0f..1f && d.y in 0f..1f && d.size in .04f..1f && d.confidence in .60f..1f
    private fun cost(t: Track, d: Detection, now: Long): Float {
        val elapsed=(now-t.time).coerceAtMost(350).toFloat()
        val px=(t.detection.x+(t.vx*elapsed).coerceIn(-.18f,.18f)).coerceIn(0f,1f)
        val py=(t.detection.y+(t.vy*elapsed).coerceIn(-.18f,.18f)).coerceIn(0f,1f)
        val positions=hypot(d.x-px,d.y-py)
        val size=abs(d.size-t.detection.size)/maxOf(d.size,t.detection.size)
        return if (positions > .23f || size > .50f) Float.POSITIVE_INFINITY
            else positions + .16f*size
    }

    companion object {
        const val LIMIT=4
        const val RETAIN_MS=900L
        private const val MISSING_COST=.30f
        private const val AMBIGUITY_MARGIN=.035f
    }
}
