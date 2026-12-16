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

/** Square guide-aligned references; AI examples are explicitly distinguished from credited photographs. */
internal object MoonLicensedDirectorPhotos {
    data class Credit(val res: Int, val author: String, val license: String, val source: String, val licenseUrl: String,
                      val changesRes: Int, val guide: List<DirectorStroke>, val crop: Rect? = null,
                      val generated: Boolean = false, val aspect: Float = 1f) {
        fun licenseLabel(context: Context): String =
            if (license == "PD-self") context.getString(R.string.moon_director_photo_pd_self) else license
    }
    fun find(id: String): Credit? = when (id) {
        "architecture-depth" -> Credit(R.drawable.moon_ref_corridor_pattayapatrol,
             "PattayaPatrol",
             "CC BY-SA 4.0",
             "https://commons.wikimedia.org/wiki/File:DFC_4646_Endless_rows_of_sleek_wooden_mailboxes_line_a_dimly_lit_corridor_creating_a_modern_symmetrical_tunnel_of_everyday_life.jpg",
             "https://creativecommons.org/licenses/by-sa/4.0/",
             R.string.moon_director_photo_changes_simple,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "architecture-axis" -> Credit(R.drawable.moon_ref_axis_lincoln_nps,
             "National Park Service Digital Image Archives", "Public domain (NPS)",
             "https://commons.wikimedia.org/wiki/File:Lincoln_Memorial_Lincoln_1383.jpg",
             "https://www.nps.gov/aboutus/disclaimer.htm", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(173, 0, 772, 599))
        "architecture-rhythm" -> Credit(R.drawable.moon_ref_grid_wilfredor,
             "Wilfredo Rodríguez (Wilfredor)", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Grid_of_windows_on_a_residential_slab_block,_São_Paulo.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(25, 48, 475, 498))
        "landscape-diagonal" -> Credit(R.drawable.moon_ref_path_chrisdealy,
             "Chrisdealy", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Original_front_door_entrance.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(50, 213, 500, 663))
        "food-table-triangle" -> Credit(R.drawable.moon_ref_table_tisa0603,
             "Tisa0603", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Foods_on_table.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(0, 92, 500, 592))
        "architecture-rise" -> Credit(R.drawable.moon_ref_rise_scottwebb,
             "Scott Webb", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Upshot_two_skyscrapers_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(0, 220, 500, 720))
        "stage-instrument-detail" -> Credit(R.drawable.moon_ref_guitar_robertasorge,
             "Roberta Sorge", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Guitar_headstock_during_a_performance_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(95, 0, 735, 640))
        "landscape-ground" -> Credit(R.drawable.moon_ref_dunes_z3lvs,
             "Z3lvs", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Rippled_sand_with_shrubs_and_a_distant_mountain_range,_Mesquite_Flat_Sand_Dunes,_Death_Valley_National_Park.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(365, 175, 905, 715))
        "stage-layers" -> Credit(R.drawable.moon_ref_layers_melanie,
             "Melanie van Leeuwen", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Front_row_audience_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(220, 0, 860, 640))
        "stage-performer" -> Credit(R.drawable.moon_ref_sidelight_delpelteau,
             "Marc-Antoine Dépelteau", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Silhouettes_on_a_dark_stage_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(0, 0, 640, 640))
        "landscape-horizon" -> Credit(R.drawable.moon_ref_horizon_kyou,
             "Kyou 1868",
             "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Picture_of_Sea.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/",
             R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(60, 113, 900, 953))
        "landscape-waterline" -> Credit(R.drawable.moon_ref_waterline_captain76,
             "Captain76 / DavidArthur",
             "CC BY-SA 3.0",
             "https://commons.wikimedia.org/wiki/File:Lake_Motosu03.jpg",
             "https://creativecommons.org/licenses/by-sa/3.0/",
             R.string.moon_director_photo_changes_simple,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "food-table" -> Credit(R.drawable.moon_ref_overhead_perkins,
            "Douglas Perkins",
            "CC0 1.0",
            "https://commons.wikimedia.org/wiki/File:Miso_soup_overhead.jpg",
            "https://creativecommons.org/publicdomain/zero/1.0/",
            R.string.moon_director_photo_changes_clean,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "landscape-leading-s" -> Credit(R.drawable.moon_ref_road_captain76,
            "Captain76",
            "PD-self",
            "https://commons.wikimedia.org/wiki/File:Winding_road.jpg",
            "https://creativecommons.org/publicdomain/mark/1.0/",
            R.string.moon_director_photo_changes_clean,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "architecture-frame" -> Credit(R.drawable.moon_ref_archway_boyol,
            "Boyol926",
            "CC0 1.0",
            "https://commons.wikimedia.org/wiki/File:Historic_Stone_Archway_Entrance.jpg",
            "https://creativecommons.org/publicdomain/zero/1.0/",
            R.string.moon_director_photo_changes_clean,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "product-focus" -> Credit(R.drawable.moon_ref_ceramic_daderot,
            "Daderot",
            "CC0 1.0",
            "https://commons.wikimedia.org/wiki/File:Bowl_from_China,_18th_century_AD,_ceramics_-_Museum_of_Vietnamese_History_-_Ho_Chi_Minh_City_-_DSC05809.JPG",
            "https://creativecommons.org/publicdomain/zero/1.0/",
            R.string.moon_director_photo_changes_letterbox,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))))
        "food-detail" -> Credit(R.drawable.moon_ref_plate_pixella,
             "www.Pixel.la Free Stock Photos", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Food-plate-wood-restaurant_(23696743244).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(151, 0, 791, 640))
        "product-duo-balance" -> Credit(R.drawable.moon_ref_duo_karlchor,
             "Karl Chor", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Coffee_with_cream_and_sugar_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(137, 0, 773, 636))
        "product-copy-space" -> Credit(R.drawable.moon_ref_copy_isaac,
             "Isaac Benhesed", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Minimalist_black_coffee_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(320, 0, 960, 640))
        "food-counter-space" -> Credit(R.drawable.moon_ref_counter_lastovskiy,
             "Dave Lastovskiy", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Healthy_Work_Lunch_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(140, 120, 660, 640))
        "pilot-street-look-back" -> Credit(R.drawable.moon_ref_pilot_street_look_back,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = MoonDirectorPortraitPilot.ASPECT)
        "pilot-cafe-cheek-rest" -> Credit(R.drawable.moon_ref_pilot_cafe_cheek_rest,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = MoonDirectorPortraitPilot.ASPECT)
        "pilot-selfie-hat-brim" -> Credit(R.drawable.moon_ref_pilot_selfie_hat,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = MoonDirectorPortraitPilot.ASPECT)
        "pilot-pedestrian-stride" -> Credit(R.drawable.moon_ref_pilot_pedestrian_stride,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = MoonDirectorPortraitPilot.ASPECT)
        "pilot-duo-walk-talk" -> Credit(R.drawable.moon_ref_pilot_duo_walk_talk,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = MoonDirectorPortraitPilot.ASPECT)
        "selfie-shoulder-return" -> Credit(R.drawable.moon_ref_selfie_shoulder_return,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "selfie-environment-space" -> Credit(R.drawable.moon_ref_selfie_environment_space,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "selfie-table-overhead" -> Credit(R.drawable.moon_ref_selfie_table_overhead,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "selfie-angle-window" -> Credit(R.drawable.moon_ref_selfie_angle_window,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "doka-full-mirror" -> Credit(R.drawable.moon_ref_selfie_mirror_doka,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = .75f)
        "group-four-single-row" -> Credit(R.drawable.moon_ref_generated_group_four,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "group-five-staggered" -> Credit(R.drawable.moon_ref_generated_group_five,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "duo-back-to-back" -> Credit(R.drawable.moon_ref_generated_duo_back,
             "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "duo-facing-inward" -> Credit(R.drawable.moon_ref_duo_bishop,
             "Jeremy Bishop", "CC0 1.0",
             "https://commons.wikimedia.org/wiki/File:Two_women_ocean_sunset_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(191, 100, 731, 640))
        "negative-portrait" -> Credit(R.drawable.moon_ref_negative_jeremy,
             "Jeremy Bishop", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Woman_walking_on_sand_beach_(Unsplash).jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(140, 60, 680, 600))
        "half-portrait" -> Credit(R.drawable.moon_ref_half_wooten,
             "Gregory Wooten (Wootsy1961)", "CC0 1.0", "https://commons.wikimedia.org/wiki/File:Gregory_Wooten.jpg",
             "https://creativecommons.org/publicdomain/zero/1.0/", R.string.moon_director_photo_changes_live_crop,
             MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), Rect(0, 136, 720, 856))
        "couple-offset-pair" -> Credit(R.drawable.moon_ref_pose_couple_offset_pair,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "duo-side-by-side" -> Credit(R.drawable.moon_ref_pose_duo_side_by_side,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "group-three-wedge" -> Credit(R.drawable.moon_ref_pose_group_three_wedge,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "stance-center" -> Credit(R.drawable.moon_ref_pose_stance_center,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "doka-full-sline" -> Credit(R.drawable.moon_ref_pose_doka_full_sline,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = .75f)
        "doka-full-crossleg" -> Credit(R.drawable.moon_ref_pose_doka_full_crossleg,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = .75f)
        "doka-full-wall" -> Credit(R.drawable.moon_ref_pose_doka_full_wall,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = .75f)
        "doka-full-walking" -> Credit(R.drawable.moon_ref_pose_doka_full_walking,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true, aspect = .75f)
        "night-neon" -> Credit(R.drawable.moon_ref_scene_night_neon,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "night-silhouette" -> Credit(R.drawable.moon_ref_scene_night_silhouette,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "street-crossing" -> Credit(R.drawable.moon_ref_scene_street_crossing,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "street-waiting" -> Credit(R.drawable.moon_ref_scene_street_waiting,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "travel-landmark" -> Credit(R.drawable.moon_ref_scene_travel_landmark,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "cafe-window" -> Credit(R.drawable.moon_ref_scene_cafe_window,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "sitting-steps" -> Credit(R.drawable.moon_ref_scene_sitting_steps,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "walking-toward" -> Credit(R.drawable.moon_ref_scene_walking_toward,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "pet-low-angle" -> Credit(R.drawable.moon_ref_scene_pet_low_angle,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
        "child-eye-level" -> Credit(R.drawable.moon_ref_scene_child_eye_level,
            "Moon-Cam", "", "", "", R.string.moon_director_reference_ai_disclosure,
            MoonDirectorPracticalGuides.strokes(checkNotNull(MoonDirectorTemplate.find(id))), generated = true)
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
