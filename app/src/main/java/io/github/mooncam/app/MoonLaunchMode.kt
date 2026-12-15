package io.github.mooncam.app

internal enum class MoonLaunchMode(val label: String, private val fixedMode: Int?) {
    PHOTO("拍照", 0),
    LAST("记住上次模式", null),
    DIRECT("AI 直出", 1),
    VIDEO("录像", -1);

    fun resolve(last: Int): Int = fixedMode ?: valid(last)

    companion object {
        const val PREF = "moon_open_camera_mode"
        const val LAST_MODE = "moon_last_camera_mode"
        const val INSTANCE_MODE = "moon_instance_camera_mode"
        fun fromName(name: String?): MoonLaunchMode = entries.firstOrNull { it.name == name } ?: PHOTO
        fun restore(instance: Int?, stored: String?, last: Int): Int =
            instance?.takeIf { it in -1..1 } ?: fromName(stored).resolve(last)
        private fun valid(mode: Int): Int = mode.takeIf { it in -1..1 } ?: 0
    }
}
