package io.github.mooncam.app

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot

/** UI-independent geometry. The source adapter must map rotated crop into display coordinates. */
internal object MoonDirectorPoseDecision {
    data class Joint(val x: Float, val y: Float, val confidence: Float)
    data class Profile(val centerX: Float, val centerY: Float, val subjectHeight: Float,
                       val targetAngles: List<TargetAngle>,
                       val positionTolerance: Float = .09f, val scaleTolerance: Float = .15f)
    data class TargetAngle(val a: Int, val vertex: Int, val b: Int, val degrees: Float,
                           val tolerance: Float)
    enum class Instruction { UNKNOWN, LEFT, RIGHT, UP, DOWN, NEARER, FARTHER, ADJUST_POSE, READY }

    /** Half portraits use visible eyes and shoulders, never off-frame hips. */
    fun evaluateHalfPortrait(joints: List<Joint>, mirror: Boolean, aspect: Float): Instruction {
        if (!aspect.isFinite() || aspect <= 0f) return Instruction.UNKNOWN
        val squareW = minOf(1f, 1f / aspect)
        val squareH = minOf(1f, aspect)
        val targetX = if (mirror) .511f else .489f
        val profile = Profile(
            centerX = .5f + (targetX - .5f) * squareW,
            centerY = .5f + (.464f - .5f) * squareH,
            subjectHeight = .26f * squareH,
            targetAngles = listOf(TargetAngle(12, 11, 2, 33f, 20f),
                TargetAngle(11, 12, 5, 33f, 20f)),
            positionTolerance = .09f * minOf(squareW, squareH),
            scaleTolerance = .1f * squareH,
        )
        return evaluate(joints, profile, 2, listOf(11, 12), listOf(11, 12), aspect)
    }

    fun evaluate(
        joints: List<Joint>, profile: Profile, topId: Int, bottomIds: List<Int>,
        torsoIds: List<Int>, aspect: Float
    ): Instruction {
        if (!aspect.isFinite() || aspect <= 0f || bottomIds.isEmpty() ||
            torsoIds.distinct().size < 2 || !validProfile(profile)) return Instruction.UNKNOWN
        val mustSee=(torsoIds + topId + bottomIds + profile.targetAngles.flatMap { listOf(it.a,it.vertex,it.b) }).distinct()
        if (mustSee.any { index ->
            val point = joints.getOrNull(index) ?: return@any true
            point.confidence < .55f || !point.confidence.isFinite() || point.x !in 0f..1f || point.y !in 0f..1f
        }) return Instruction.UNKNOWN
        val measured = profile.targetAngles.map {
            val angle=angle(joints[it.a],joints[it.vertex],joints[it.b],aspect)
                ?: return Instruction.UNKNOWN
            angle to it
        }
        val height = bottomIds.maxOf { joints[it].y }-joints[topId].y
        if (height <= .04f) return Instruction.UNKNOWN
        val x = torsoIds.map { joints[it].x }.average().toFloat()
        val y = joints[topId].y + height/2f
        val dx = profile.centerX-x
        val dy = profile.centerY-y
        if (abs(dx) > profile.positionTolerance || abs(dy) > profile.positionTolerance) {
            return if (abs(dx) >= abs(dy)) {
                if (dx > 0) Instruction.RIGHT else Instruction.LEFT
            } else if (dy > 0) Instruction.DOWN else Instruction.UP
        }
        val scaleError = profile.subjectHeight-height
        if (abs(scaleError)>profile.scaleTolerance)
            return if (scaleError>0) Instruction.NEARER else Instruction.FARTHER
        if (measured.any { (a,b) -> abs(a-b.degrees)>b.tolerance }) return Instruction.ADJUST_POSE
        return Instruction.READY
    }

    // Invalid imported or stale profiles must never produce "ready".
    private fun validProfile(profile: Profile) =
        profile.centerX in 0f..1f && profile.centerY in 0f..1f &&
        profile.subjectHeight > 0f && profile.subjectHeight <= 1f &&
        profile.positionTolerance in 0f..1f && profile.scaleTolerance in 0f..1f &&
        profile.targetAngles.isNotEmpty() && profile.targetAngles.all {
            it.degrees in 0f..180f && it.tolerance in 0f..180f
        }

    private fun angle(a: Joint, vertex: Joint, b: Joint, aspect: Float): Float? {
        val ax=((a.x-vertex.x)*aspect).toDouble()
        val ay=(a.y-vertex.y).toDouble()
        val bx=((b.x-vertex.x)*aspect).toDouble()
        val by=(b.y-vertex.y).toDouble()
        val len=hypot(ax,ay)*hypot(bx,by)
        if (len < 1e-7) return null
        return Math.toDegrees(acos(((ax*bx+ay*by)/len).coerceIn(-1.0,1.0))).toFloat()
    }
}
