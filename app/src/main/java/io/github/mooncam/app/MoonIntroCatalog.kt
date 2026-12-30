package io.github.mooncam.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/** First launch: AI Direct first, composition director last. Help carries the rest. */
internal object MoonIntroCatalog {
    enum class Exit { SHOOT, CONTINUE, CREATE_ACCOUNT, OPEN_LIBRARY }

    data class Chapter(
        val frame: String,
        @StringRes val title: Int,
        @DrawableRes val art: Int,
        @StringRes val summary: Int,
        val primary: Exit,
        @StringRes val primaryLabel: Int,
        val secondary: Exit?,
        @StringRes val secondaryLabel: Int
    )

    val chapters = listOf(
        Chapter("AI DIRECT", R.string.moon_intro3_direct_title, R.drawable.onboarding_ui_direct,
            R.string.moon_intro3_direct_body,
            Exit.SHOOT, R.string.moon_intro3_try_direct,
            Exit.CONTINUE, R.string.moon_intro2_continue),
        Chapter("RECIPES", R.string.moon_intro3_market_title, R.drawable.onboarding_ui_market,
            R.string.moon_intro3_market_body,
            Exit.OPEN_LIBRARY, R.string.moon_intro3_pick_recipe,
            Exit.CONTINUE, R.string.moon_intro2_continue),
        Chapter("DEVELOP", R.string.moon_intro3_develop_title, R.drawable.onboarding_ui_develop,
            R.string.moon_intro3_develop_body,
            Exit.CREATE_ACCOUNT, R.string.moon_intro2_create_account,
            Exit.SHOOT, R.string.moon_intro2_shoot_first),
        Chapter("DIRECTOR", R.string.moon_intro3_director_title, R.drawable.onboarding_ui_director,
            R.string.moon_intro3_director_body,
            Exit.SHOOT, R.string.moon_intro2_start,
            Exit.SHOOT, R.string.moon_intro3_try_director)
    )
}
