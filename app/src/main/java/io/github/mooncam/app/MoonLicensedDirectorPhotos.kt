package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.core.content.ContextCompat
import android.widget.ImageView
import android.widget.FrameLayout

/** Guide-aligned references. Since 2026-12-17 all 64 are AI-generated
 * (core12 + rest44 + viral8, cut from contact sheets); the former credited
 * photographs and their crop rects were replaced. Inspiration: influencer /
 * excellent-case poses only, no original photo embedded. */
internal object MoonLicensedDirectorPhotos {
    data class Credit(val res: Int, val author: String, val license: String, val source: String, val licenseUrl: String,
                      val changesRes: Int, val guide: List<DirectorStroke>, val crop: Rect? = null,
                      val generated: Boolean = false, val aspect: Float = 1f) {
        fun licenseLabel(context: Context): String =
            if (license == "PD-self") context.getString(R.string.moon_director_photo_pd_self) else license
    }
    fun find(id: String): Credit? = when (id) {
        "doka-full-sline" -> Credit(R.drawable.moon_ref_pose_doka_full_sline,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "doka-full-crossleg" -> Credit(R.drawable.moon_ref_pose_doka_full_crossleg,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "doka-full-wall" -> Credit(R.drawable.moon_ref_pose_doka_full_wall,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "doka-full-walking" -> Credit(R.drawable.moon_ref_pose_doka_full_walking,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pilot-street-look-back" -> Credit(R.drawable.moon_ref_pilot_street_look_back,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pilot-cafe-cheek-rest" -> Credit(R.drawable.moon_ref_pilot_cafe_cheek_rest,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pilot-selfie-hat-brim" -> Credit(R.drawable.moon_ref_pilot_selfie_hat,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "selfie-shoulder-return" -> Credit(R.drawable.moon_ref_selfie_shoulder_return,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "duo-side-by-side" -> Credit(R.drawable.moon_ref_pose_duo_side_by_side,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "duo-back-to-back" -> Credit(R.drawable.moon_ref_generated_duo_back,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "sitting-steps" -> Credit(R.drawable.moon_ref_scene_sitting_steps,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "walking-toward" -> Credit(R.drawable.moon_ref_scene_walking_toward,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "street-third" -> Credit(R.drawable.moon_pose_street,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "moon_director_selfie_hand" -> Credit(R.drawable.moon_pose_selfie,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "stance-center" -> Credit(R.drawable.moon_ref_pose_stance_center,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "negative-portrait" -> Credit(R.drawable.moon_ref_negative_jeremy,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "half-portrait" -> Credit(R.drawable.moon_ref_half_wooten,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "cafe-window" -> Credit(R.drawable.moon_ref_scene_cafe_window,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "child-eye-level" -> Credit(R.drawable.moon_ref_scene_child_eye_level,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pilot-pedestrian-stride" -> Credit(R.drawable.moon_ref_pilot_pedestrian_stride,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "selfie-environment-space" -> Credit(R.drawable.moon_ref_selfie_environment_space,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "selfie-table-overhead" -> Credit(R.drawable.moon_ref_selfie_table_overhead,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "selfie-angle-window" -> Credit(R.drawable.moon_ref_selfie_angle_window,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "doka-full-mirror" -> Credit(R.drawable.moon_ref_selfie_mirror_doka,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "couple-offset-pair" -> Credit(R.drawable.moon_ref_pose_couple_offset_pair,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "duo-facing-inward" -> Credit(R.drawable.moon_ref_duo_bishop,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "group-three-wedge" -> Credit(R.drawable.moon_ref_pose_group_three_wedge,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "group-four-single-row" -> Credit(R.drawable.moon_ref_generated_group_four,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "group-five-staggered" -> Credit(R.drawable.moon_ref_generated_group_five,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pilot-duo-walk-talk" -> Credit(R.drawable.moon_ref_pilot_duo_walk_talk,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "night-neon" -> Credit(R.drawable.moon_ref_scene_night_neon,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "night-silhouette" -> Credit(R.drawable.moon_ref_scene_night_silhouette,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "street-crossing" -> Credit(R.drawable.moon_ref_scene_street_crossing,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "street-waiting" -> Credit(R.drawable.moon_ref_scene_street_waiting,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "travel-landmark" -> Credit(R.drawable.moon_ref_scene_travel_landmark,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "pet-low-angle" -> Credit(R.drawable.moon_ref_scene_pet_low_angle,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = .8f)
        "architecture-axis" -> Credit(R.drawable.moon_ref_axis_lincoln_nps,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "architecture-depth" -> Credit(R.drawable.moon_ref_corridor_pattayapatrol,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "architecture-frame" -> Credit(R.drawable.moon_ref_archway_boyol,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "architecture-rise" -> Credit(R.drawable.moon_ref_rise_scottwebb,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "architecture-rhythm" -> Credit(R.drawable.moon_ref_grid_wilfredor,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "landscape-horizon" -> Credit(R.drawable.moon_ref_horizon_kyou,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "landscape-diagonal" -> Credit(R.drawable.moon_ref_path_chrisdealy,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "landscape-ground" -> Credit(R.drawable.moon_ref_dunes_z3lvs,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "landscape-waterline" -> Credit(R.drawable.moon_ref_waterline_captain76,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "landscape-leading-s" -> Credit(R.drawable.moon_ref_road_captain76,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "food-table" -> Credit(R.drawable.moon_ref_overhead_perkins,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "food-detail" -> Credit(R.drawable.moon_ref_plate_pixella,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "food-table-triangle" -> Credit(R.drawable.moon_ref_table_tisa0603,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "food-counter-space" -> Credit(R.drawable.moon_ref_counter_lastovskiy,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "product-focus" -> Credit(R.drawable.moon_ref_ceramic_daderot,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "product-duo-balance" -> Credit(R.drawable.moon_ref_duo_karlchor,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "product-copy-space" -> Credit(R.drawable.moon_ref_copy_isaac,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "stage-performer" -> Credit(R.drawable.moon_ref_sidelight_delpelteau,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "stage-instrument-detail" -> Credit(R.drawable.moon_ref_guitar_robertasorge,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "stage-layers" -> Credit(R.drawable.moon_ref_layers_melanie,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-wide-shoe" -> Credit(R.drawable.moon_ref_viral_wide_shoe,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-jump-split" -> Credit(R.drawable.moon_ref_viral_jump_split,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-peek-fingers" -> Credit(R.drawable.moon_ref_viral_peek_fingers,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-mirror-duo" -> Credit(R.drawable.moon_ref_viral_mirror_duo,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-wall-gravity" -> Credit(R.drawable.moon_ref_viral_wall_gravity,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-spin-skirt" -> Credit(R.drawable.moon_ref_viral_spin_skirt,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-rain-glass" -> Credit(R.drawable.moon_ref_viral_rain_glass,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        "viral-blinds-shadow" -> Credit(R.drawable.moon_ref_viral_blinds_shadow,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))),
            generated = true, aspect = 1f)
        else -> null
    }
    class SquarePhoto(context: Context, private val credit: Credit) : FrameLayout(context) {
        private var lines = false
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            setWillNotDraw(false)
            val crop = credit.crop
            val photo = if (crop == null) ImageView(context).apply {
                setImageResource(credit.res)
                scaleType=ImageView.ScaleType.FIT_CENTER
            } else object : View(context) {
                private val bitmap = (ContextCompat.getDrawable(context, credit.res) as BitmapDrawable).bitmap
                private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                private val to = RectF()
                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    val size = minOf(w, h).toFloat()
                    val x = (w - size) / 2f
                    val y = (h - size) / 2f
                    to.set(x, y, x + size, y + size)
                }
                override fun onDraw(canvas: Canvas) {
                    if (!to.isEmpty) canvas.drawBitmap(bitmap, crop, to, paint)
                }
            }
            addView(photo, LayoutParams(-1, -1))
            contentDescription = if (credit.generated) context.getString(R.string.moon_director_reference_ai)
                else context.getString(R.string.moon_director_photo_credit_read, credit.author)
        }
        fun showLines(value: Boolean) { lines=value;invalidate() }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if(!lines) return
            if (width<=0 || height<=0) return
            val square = MoonDirectorGuideGeometry.fit(
                MoonDirectorGuideGeometry.Box(0f,0f,width.toFloat(),height.toFloat()),credit.aspect)
            val d=resources.displayMetrics.density
            for (stroke in credit.guide) {
                val edges = if (stroke.closed) stroke.points.size else stroke.points.lastIndex
                for (i in 0 until edges) {
                    val a = square.point(stroke.points[i])
                    val b = square.point(stroke.points[(i+1) % stroke.points.size])
                    ink.color=Color.argb(150,9,13,17);ink.strokeWidth=2.6f*d
                    canvas.drawLine(a.x,a.y,b.x,b.y,ink)
                    ink.color=Color.argb(225,252,237,203);ink.strokeWidth=1.3f*d
                    canvas.drawLine(a.x,a.y,b.x,b.y,ink)
                }
            }
        }
    }
}
