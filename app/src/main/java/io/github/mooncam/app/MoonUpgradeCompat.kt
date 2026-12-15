package io.github.mooncam.app

/** Existing installation keys are intentionally preserved; only this boundary knows the old identifiers. */
internal object MoonUpgradeCompat {
    const val CAMERA_PREFS = "nxt_camera_preferences"
    const val GRADE_PREFS = "nxt_camera_grade_presets"
    const val QUEUE_PREFS = "next_camera_generation_queue"
    const val RESULT_LINK_PREFS = "next_camera_import_links"
    const val SECURE_KEY_ALIAS = "nxt_cam_openai_key"
    const val WORK_CHAIN = "nxt_processing_queue"
    const val NOTIFICATION_CHANNEL = "nxt_processing"
    const val PREVIOUS_ALBUM = "NXT-CAM"
    const val PREVIOUS_PREFIX = "NXTCAM"
}
