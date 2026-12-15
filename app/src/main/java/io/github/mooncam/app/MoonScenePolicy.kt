package io.github.mooncam.app

/** Optical observations, never claims about a venue, identity or time of day. */
internal enum class MoonSceneSubject(val minConfidence: Float, val hint: String) {
    PERSON(.64f, "人物"), PET(.69f, "宠物"), VEHICLE(.72f, "交通工具"),
    PLANT(.72f, "植物"), FOOD(.70f, "食物");
}
internal data class MoonSceneBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val area: Float get() = (right - left) * (bottom - top)
    fun valid() = listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f } && right > left && bottom > top
    fun iou(other: MoonSceneBox): Float {
        val common = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f) *
            (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
        return common / (area + other.area - common)
    }
}

internal data class MoonSceneDetection(val label: String, val score: Float, val box: MoonSceneBox)
internal data class MoonSceneObservation(val subjects: Map<MoonSceneSubject, Float>, val visiblePersonCount: Int)
internal object MoonScenePolicy {
    private val knownLabels = mapOf(
        "person" to MoonSceneSubject.PERSON, "cat" to MoonSceneSubject.PET, "dog" to MoonSceneSubject.PET,
        "car" to MoonSceneSubject.VEHICLE, "motorcycle" to MoonSceneSubject.VEHICLE,
        "bicycle" to MoonSceneSubject.VEHICLE, "bus" to MoonSceneSubject.VEHICLE, "truck" to MoonSceneSubject.VEHICLE,
        "potted plant" to MoonSceneSubject.PLANT,
        "banana" to MoonSceneSubject.FOOD, "apple" to MoonSceneSubject.FOOD, "orange" to MoonSceneSubject.FOOD,
        "sandwich" to MoonSceneSubject.FOOD, "broccoli" to MoonSceneSubject.FOOD, "carrot" to MoonSceneSubject.FOOD,
        "hot dog" to MoonSceneSubject.FOOD, "pizza" to MoonSceneSubject.FOOD, "donut" to MoonSceneSubject.FOOD,
        "cake" to MoonSceneSubject.FOOD,
    )
    val allowlist = knownLabels.keys.toList()

    fun observe(detections: List<MoonSceneDetection>): MoonSceneObservation {
        val subjects = mutableMapOf<MoonSceneSubject, Float>()
        val people = mutableListOf<MoonSceneBox>()
        detections.sortedByDescending { it.score }.forEach { result ->
            val subject = knownLabels[result.label] ?: return@forEach
            if (!result.score.isFinite() || result.score !in subject.minConfidence..1f ||
                !result.box.valid() || result.box.area < .012f) return@forEach
            subjects[subject] = maxOf(result.score, subjects[subject] ?: 0f)
            if (subject == MoonSceneSubject.PERSON && people.none { it.iou(result.box) >= .55f }) people += result.box
        }
        return MoonSceneObservation(subjects, people.size)
    }
}

/** Lives only on the scene worker. Stable count means consistent visible detections, not true occupancy. */
internal class MoonSceneStability {
    data class Update(val observation: MoonSceneObservation, val changed: Boolean)

    private data class Key(val subjects: Set<MoonSceneSubject>, val count: Int)
    private var candidate: Key? = null
    private var stable: Key? = null
    private var repeats = 0
    private var lastTimestamp = -1L
    private var changedAt: Long? = null

    fun accept(frameAtMs: Long, result: MoonSceneObservation): Update? {
        if (frameAtMs <= lastTimestamp) return null
        val staleGap = lastTimestamp >= 0 && frameAtMs - lastTimestamp > 5_000L
        lastTimestamp = frameAtMs
        if (staleGap) { candidate = null; stable = null; changedAt = null; repeats = 0 }
        val key = Key(result.subjects.keys.toSet(), result.visiblePersonCount)
        if (candidate != key) { candidate = key; repeats = 1 } else { repeats = (repeats + 1).coerceAtMost(3) }
        val changed = changedAt
        if (key == stable) return Update(result, changed = false)
        if (repeats < (if (key.subjects.isEmpty()) 3 else 2) || (changed != null && frameAtMs - changed < 1_500L)) return null
        stable = key
        changedAt = frameAtMs
        return Update(result, changed = true)
    }
}
