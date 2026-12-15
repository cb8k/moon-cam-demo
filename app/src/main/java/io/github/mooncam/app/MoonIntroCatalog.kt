package io.github.mooncam.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/** First launch and the manual share the same chapter order and artwork. */
internal object MoonIntroCatalog {
    data class Chapter(
        val frame: String,
        @StringRes val title: Int,
        @DrawableRes val art: Int,
        @StringRes val summary: Int,
        val helpId: String
    )

    val chapters = listOf(
        Chapter("VIEWFINDER", R.string.moon_intro_gesture_title, R.drawable.onboarding_architecture,
            R.string.moon_intro_gesture_body,
            "gesture"),
        Chapter("DIRECTOR", R.string.moon_intro_director_title, R.drawable.moon_director_atlas,
            R.string.moon_intro_director_body,
            "director"),
        Chapter("DEVELOP", R.string.moon_intro_api_title, R.drawable.onboarding_roll,
            R.string.moon_intro_api_body,
            "api"),
        Chapter("CONTACT SHEET", R.string.moon_intro_results_title, R.drawable.onboarding_compare,
            R.string.moon_intro_results_body,
            "results"),
        Chapter("SECOND EXPOSURE", R.string.moon_intro_versions_title, R.drawable.onboarding_portrait,
            R.string.moon_intro_versions_body,
            "versions"),
        Chapter("CAMERA ROLL", R.string.moon_intro_local_photo_title, R.drawable.moon_film_sample_scenic,
            R.string.moon_intro_local_photo_body,
            "local_photo"),
        Chapter("FIELD NOTES", R.string.moon_intro_import_prompt_title, R.drawable.moon_film_camera_instant,
            R.string.moon_intro_import_prompt_body,
            "import_prompt"),
        Chapter("MOTION", R.string.moon_intro_video_specs_title, R.drawable.moon_film_sample_night,
            R.string.moon_intro_video_specs_body,
            "video_specs"),
        Chapter("MARK & KEEP", R.string.moon_intro_favorites_title, R.drawable.moon_film_camera_35,
            R.string.moon_intro_favorites_body,
            "favorites")
    )
}
