package io.github.mooncam.app

import android.content.Context

/** Disclose the exact service independently of the generation brand attached to a saved key. */
internal fun Context.visionProviderDisplayName(provider: ImageProvider): String = when (provider) {
    ImageProvider.OPENAI -> "OpenAI"
    ImageProvider.QWEN -> getString(R.string.moon_vision_qwen_provider)
    else -> error("No reading integration for this provider")
}
