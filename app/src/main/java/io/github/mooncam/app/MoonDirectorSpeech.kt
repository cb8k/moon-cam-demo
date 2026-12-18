package io.github.mooncam.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Only the short built-in instructions, and only through an installed non-network voice. */
internal class MoonDirectorSpeech(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var offlineVoice = false
    private var active = false
    private var closed = false
    private var lastLine: String? = null
    /** 离线语音不可用时回调一次（让用户知道为什么没声音，而不是静默失效）。 */
    var onUnavailable: (() -> Unit)? = null
    private var lastAt = -4_000L

    fun start(locale: Locale) {
        if (closed) return
        active = true
        if (engine != null) {
            if (initialized && !offlineVoice) onUnavailable?.invoke()
            return
        }
        engine = runCatching {
            TextToSpeech(app) { status ->
                ui.post {
                    if (!closed && status != TextToSpeech.SUCCESS) onUnavailable?.invoke()
                    if (!closed && status == TextToSpeech.SUCCESS) {
                        initialized = true
                        val tts = engine ?: return@post
                        offlineVoice = runCatching {
                            val voice = tts.voices.orEmpty().filter { voice ->
                                !voice.isNetworkConnectionRequired &&
                                    voice.locale.language == locale.language &&
                                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
                            }.minByOrNull { if (it.locale == locale) 0 else 1 } ?: return@runCatching false
                            tts.setVoice(voice) == TextToSpeech.SUCCESS
                        }.getOrDefault(false)
                        if (!offlineVoice) onUnavailable?.invoke()
                    }
                }
            }
        }.getOrNull()
    }

    fun suggest(text: String, nowMs: Long) {
        if (!active || !initialized || !offlineVoice || closed || text.isBlank() ||
            nowMs - lastAt < 2_400L || (text == lastLine && nowMs - lastAt < 7_000L)) return
        val spoken = runCatching { engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "moon-director-$nowMs") }
            .getOrNull()
        if (spoken == TextToSpeech.SUCCESS) {
            lastLine = text
            lastAt = nowMs
        }
    }

    fun stop() {
        active = false
        runCatching { engine?.stop() }
    }

    override fun close() {
        closed = true
        stop()
        runCatching { engine?.shutdown() }
        engine = null
    }
}
