package io.github.mooncam.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.SoundPool
import android.os.Build

/** Optional original local cues. They are never mixed into the recorder. */
internal class MoonCameraSounds(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val ready = mutableSetOf<Int>()
    private val pool = SoundPool.Builder().setMaxStreams(1)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val platform = MediaActionSound()
    private val clips: List<Int>
    private var released = false

    init {
        pool.setOnLoadCompleteListener { _, id, status -> if (!released && status == 0) ready.add(id) }
        clips = listOf(R.raw.moon_retro_ccd, R.raw.moon_retro_35, R.raw.moon_retro_instant,
            R.raw.moon_retro_8_start, R.raw.moon_retro_8_stop).map { pool.load(context, it, 1) }
        if (required()) {
            platform.load(MediaActionSound.SHUTTER_CLICK)
            platform.load(MediaActionSound.START_VIDEO_RECORDING)
        }
    }

    fun photo(body: RetroCameraBody?, enabled: Boolean) {
        if (released) return
        if (required()) {
            platform.play(MediaActionSound.SHUTTER_CLICK)
            return
        }
        when (body) {
            RetroCameraBody.CCD -> optional(0, enabled)
            RetroCameraBody.FILM_35 -> optional(1, enabled)
            RetroCameraBody.INSTANT -> optional(2, enabled)
            else -> Unit
        }
    }

    fun beforeRecording(body: RetroCameraBody?, enabled: Boolean): Long {
        if (released) return 0L
        if (required()) {
            platform.play(MediaActionSound.START_VIDEO_RECORDING)
            return 230L
        }
        return if (body == RetroCameraBody.MOVIE_8 && optional(3, enabled)) 200L else 0L
    }

    fun afterRecording(body: RetroCameraBody?, enabled: Boolean) {
        if (!required() && body == RetroCameraBody.MOVIE_8) optional(4, enabled)
    }

    private fun optional(index: Int, enabled: Boolean): Boolean {
        if (!enabled || released || audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        val id = clips[index]
        return id in ready && pool.play(id, .59f, .59f, 0, 0, 1f) != 0
    }

    fun release() {
        released = true
        pool.release()
        platform.release()
        ready.clear()
    }

    companion object {
        fun required(): Boolean = Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()
    }
}
