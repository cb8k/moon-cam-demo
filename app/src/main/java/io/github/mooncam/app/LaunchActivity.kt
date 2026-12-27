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
        // 性能（2026-12-24）：提示词包/作者包磁盘缓存解析（可达数 MB JSON）
        // 提前到后台线程，与 MainActivity 布局 inflate 并行；ensureLoaded
        // 自带锁，主线程后续调用只等剩余部分，不再全程阻塞取景器。
        Thread {
            runCatching { MoonPromptPack.ensureLoaded(applicationContext) }
            runCatching { MoonAuthorPacks.ensureLoaded(applicationContext) }
        }.apply { name = "moon-pack-preload"; isDaemon = true; start() }
        val destination = if (OnboardingState.isCompleted(this)) {
            MainActivity::class.java
        } else {
            OnboardingActivity::class.java
        }
        startActivity(MoonPromptIntake.destination(this, destination, MoonPromptIntake.launcher(intent)))
        finish()
    }
}
