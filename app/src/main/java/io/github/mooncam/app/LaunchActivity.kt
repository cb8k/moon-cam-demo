package io.github.mooncam.app

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.camera.camera2.interop.ExperimentalCamera2Interop

@ExperimentalCamera2Interop
class LaunchActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        val day = MoonAppearance.isDay(newBase)
        delegate.localNightMode = when {
            MoonAppearance.choice(newBase) == MoonAppearance.Choice.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            day -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        super.attachBaseContext(MoonAppearance.withPalette(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val destination = if (OnboardingState.isCompleted(this)) {
            MainActivity::class.java
        } else {
            OnboardingActivity::class.java
        }
        startActivity(MoonPromptIntake.destination(this, destination, MoonPromptIntake.launcher(intent)))
        finish()
    }
}
