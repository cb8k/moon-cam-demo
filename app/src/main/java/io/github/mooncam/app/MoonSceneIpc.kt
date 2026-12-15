package io.github.mooncam.app

/** Synthetic QA frames only. 256px caps the byte array well below Binder's transaction limit. */
internal object MoonSceneIpc {
    const val REQUEST = 3
    const val RESULT = 4
    fun valid(stamp:Long, now:Long, width:Int, height:Int, length:Int): Boolean =
        stamp > 0 && stamp <= now && now-stamp <= 700L &&
            width in 2..256 && height in 2..256 && length == width*height
}
