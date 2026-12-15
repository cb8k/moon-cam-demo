package io.github.mooncam.app

import android.content.Context
import android.content.res.Configuration

internal object MoonAppearance {
    private const val PREFERENCES = MoonUpgradeCompat.CAMERA_PREFS
    private const val LIGHT = "light_chrome"
    private const val CHOICE = "moon_appearance_choice"

    enum class Choice(val label: String) { DAY("日间"), NIGHT("夜间"), SYSTEM("跟随系统") }

    fun choice(context: Context): Choice {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val stored = preferences.getString(CHOICE, null)
        return Choice.entries.firstOrNull { it.name == stored }
            ?: if (preferences.getBoolean(LIGHT, false)) Choice.DAY else Choice.NIGHT
    }

    fun isDay(context: Context) = when (choice(context)) {
        Choice.DAY -> true
        Choice.NIGHT -> false
        Choice.SYSTEM -> (context.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES
    }

    fun save(context: Context, choice: Choice) =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(CHOICE, choice.name).commit()

    fun withPalette(base: Context): Context {
        if (choice(base) == Choice.SYSTEM) return base
        val mode = if (isDay(base)) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
        val override = Configuration().apply {
            uiMode = (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        }
        return base.createConfigurationContext(override)
    }
}
