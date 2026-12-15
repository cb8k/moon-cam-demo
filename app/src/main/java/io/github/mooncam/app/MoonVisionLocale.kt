package io.github.mooncam.app

import java.lang.Character.UnicodeScript.*

/** Model output language is captured when the user starts the request. */
internal enum class MoonVisionLocale(val instruction: String, val maxLength: Int) {
    CHINESE("简体中文", 45),
    ENGLISH("English", 108),
    FRENCH("French", 108),
    JAPANESE("Japanese", 54);

    /** This is a script sanity check, not a language classifier or translation. */
    fun acceptsReason(value: String): Boolean {
        if (value.length !in 7..maxLength) return false
        val scripts = value.asSequence().filter { it.isLetter() }
            .map { Character.UnicodeScript.of(it.code) }.toSet()
        val kana = HIRAGANA in scripts || KATAKANA in scripts
        return when (this) {
            CHINESE -> HAN in scripts && !kana
            JAPANESE -> kana
            ENGLISH, FRENCH -> LATIN in scripts && scripts.none { it != LATIN }
        }
    }

    companion object {
        fun fromLanguage(language: String?) = when (language) {
            "en" -> ENGLISH
            "fr" -> FRENCH
            "ja" -> JAPANESE
            else -> CHINESE
        }
    }
}
