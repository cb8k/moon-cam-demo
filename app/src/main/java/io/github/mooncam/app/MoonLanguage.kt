package io.github.mooncam.app

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/** Locale is owned by AppCompat/Android, not an independent preference or a global system change. */
internal object MoonLanguage {
    private val options = listOf(
        "" to "", "zh-Hans" to "简体中文", "en" to "English", "fr" to "Français", "ja" to "日本語"
    )

    private fun currentIndex(): Int {
        val locale = AppCompatDelegate.getApplicationLocales().get(0) ?: return 0
        // Android system settings may provide a more specific variant of a configured language.
        return options.indexOfFirst { it.first.substringBefore('-') == locale.language }.coerceAtLeast(0)
    }

    private fun labels(context: Context): Array<String> =
        options.map { (tag, native) ->
            if (tag.isEmpty()) context.getString(R.string.moon_language_system) else native
        }.toTypedArray()

    fun label(context: Context): String = labels(context)[currentIndex()]

    fun choose(context: Context) {
        AlertDialog.Builder(context)
            .setTitle(R.string.moon_language)
            .setSingleChoiceItems(labels(context), currentIndex()) { dialog, index ->
                dialog.dismiss()
                if (index != currentIndex()) {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(options[index].first))
                }
            }
            .setNegativeButton(R.string.moon_short_close, null)
            .showMoonConfirmation(context)
    }
}
