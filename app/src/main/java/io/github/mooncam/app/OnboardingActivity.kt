package io.github.mooncam.app

import android.content.Context
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import kotlin.math.roundToInt
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import io.github.mooncam.app.databinding.ActivityOnboardingBinding
import io.github.mooncam.app.databinding.ItemOnboardingPageBinding

@ExperimentalCamera2Interop
class OnboardingActivity : AppCompatActivity() {
    private lateinit var binding: ActivityOnboardingBinding
    private val isReplay: Boolean by lazy { intent.getBooleanExtra(EXTRA_REPLAY, false) }

    private val pages = MoonIntroCatalog.chapters
    private val introAdapter by lazy {
        OnboardingAdapter(pages, isReplay, ::continueFrom, ::finishIntro)
    }
    private var latestInsets: WindowInsetsCompat? = null

    private fun updateContentInsets() {
        val width = binding.onboardingRoot.width
        if (width <= 0) return
        val edge = MoonIntroFrameView.edgePixels(width)
        val safe = latestInsets?.getInsets(
            WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.navigationBars() or
                WindowInsetsCompat.Type.mandatorySystemGestures()
        )
        val gutter = (10f * resources.displayMetrics.density).roundToInt()
        introAdapter.setContentInsets(
            maxOf(edge, safe?.left ?: 0) + gutter,
            maxOf(edge, safe?.top ?: 0),
            maxOf(edge, safe?.right ?: 0) + gutter,
            maxOf(edge, safe?.bottom ?: 0)
        )
    }
    private var finishingIntro = false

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
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        configureWindow()

        binding.onboardingPager.adapter = introAdapter
        binding.onboardingRoot.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateContentInsets()
        }
        // Hold only the current and neighboring chapter artworks.
        binding.onboardingPager.offscreenPageLimit = 1
        binding.onboardingPager.registerOnPageChangeCallback(
            object : ViewPager2.OnPageChangeCallback() {
                private var previousPage = 0

                override fun onPageSelected(position: Int) {
                    if (position != previousPage) {
                        binding.onboardingRoot.performHapticFeedback(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                            } else {
                                HapticFeedbackConstants.CLOCK_TICK
                            }
                        )
                        previousPage = position
                    }
                }
            }
        )

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val current = binding.onboardingPager.currentItem
                    if (current > 0) {
                        binding.onboardingPager.setCurrentItem(current - 1, android.animation.ValueAnimator.areAnimatorsEnabled())
                    } else {
                        finish()
                    }
                }
            }
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }

    private fun continueFrom(position: Int, source: View) {
        if (finishingIntro || binding.onboardingPager.currentItem != position) return
        if (position < pages.lastIndex) {
            source.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            binding.onboardingPager.setCurrentItem(position + 1, android.animation.ValueAnimator.areAnimatorsEnabled())
            return
        }

        source.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
        )
        finishIntro()
    }

    private fun finishIntro() {
        if (finishingIntro) return
        finishingIntro = true
        if (!isReplay) OnboardingState.markCompleted(this)
        if (isReplay) {
            setResult(Activity.RESULT_OK)
            finish()
        } else {
            startActivity(MoonPromptIntake.destination(this, MainActivity::class.java, MoonPromptIntake.forwarded(intent)))
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun configureWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.onboardingRoot) { _, insets ->
            latestInsets = insets
            updateContentInsets()
            insets
        }
        ViewCompat.requestApplyInsets(binding.onboardingRoot)
        hideStatusBar()
    }

    private fun hideStatusBar() {
        WindowInsetsControllerCompat(window, binding.onboardingRoot).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private class OnboardingAdapter(
        private val pages: List<MoonIntroCatalog.Chapter>,
        private val replay: Boolean,
        private val onContinue: (Int, View) -> Unit,
        private val onSkip: () -> Unit
    ) : RecyclerView.Adapter<OnboardingAdapter.PageViewHolder>() {

        private var contentInsets = androidx.core.graphics.Insets.NONE

        fun setContentInsets(left: Int, top: Int, right: Int, bottom: Int) {
            val value = androidx.core.graphics.Insets.of(left, top, right, bottom)
            if (value == contentInsets) return
            contentInsets = value
            notifyItemRangeChanged(0, itemCount, "insets")
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty()) holder.setContentInsets(contentInsets)
            else super.onBindViewHolder(holder, position, payloads)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val binding = ItemOnboardingPageBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return PageViewHolder(binding)
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
            holder.setContentInsets(contentInsets)
            holder.bind(
                page = pages[position],
                position = position,
                pageCount = pages.size,
                replay = replay,
                onContinue = onContinue,
                onSkip = onSkip
            )
        }

        override fun getItemCount(): Int = pages.size

        class PageViewHolder(
            private val binding: ItemOnboardingPageBinding
        ) : RecyclerView.ViewHolder(binding.root) {

            fun setContentInsets(insets: androidx.core.graphics.Insets) {
                binding.pageContent.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            }

            private var boundPosition = RecyclerView.NO_POSITION

            fun bind(
                page: MoonIntroCatalog.Chapter,
                position: Int,
                pageCount: Int,
                replay: Boolean,
                onContinue: (Int, View) -> Unit,
                onSkip: () -> Unit
            ) {
                if (boundPosition != position) {
                    boundPosition = position
                    binding.pageScroll.scrollTo(0, 0)
                }
                binding.pageFrame.showChapter(position)
                binding.pageEyebrow.text = "MOON / ${page.frame}"
                binding.pageTitle.setText(page.title)
                binding.pageBody.setText(page.summary)
                binding.pageArtwork.showArtwork(page.art)
                binding.pageCounter.text = "%02d / %02d".format(position + 1, pageCount)
                binding.pageCounter.contentDescription = itemView.context.getString(R.string.moon_intro_counter, position + 1, pageCount)
                if (binding.pageProgress.childCount != pageCount) {
                    val density = itemView.resources.displayMetrics.density
                    binding.pageProgress.removeAllViews()
                    repeat(pageCount) { index ->
                        binding.pageProgress.addView(View(itemView.context),
                            android.widget.LinearLayout.LayoutParams(0, (2f * density).toInt().coerceAtLeast(1), 1f).apply {
                                if (index < pageCount - 1) marginEnd = (4f * density).toInt()
                            })
                    }
                }
                repeat(pageCount) { index ->
                    binding.pageProgress.getChildAt(index).setBackgroundColor(
                        if (index == position) Color.rgb(222, 176, 179) else Color.rgb(78, 44, 53)
                    )
                }
                binding.pageSkip.setText(if (replay) R.string.moon_intro_close else R.string.moon_intro_skip)
                binding.pageSkip.setOnClickListener { onSkip() }

                val isLast = position == pageCount - 1
                binding.pageCounter.visibility = if (isLast) View.GONE else View.VISIBLE
                binding.pageAction.setText(when { !isLast -> R.string.moon_intro_continue; replay -> R.string.moon_intro_done; else -> R.string.moon_intro_start })
                binding.pageAction.gravity = if (isLast) Gravity.CENTER else Gravity.CENTER_VERTICAL
                binding.pageAction.setTextColor(if (isLast) Color.WHITE else Color.rgb(243, 232, 229))
                binding.pageAction.background = if (isLast) {
                    ColorDrawable(Color.rgb(120, 46, 63))
                } else {
                    ColorDrawable(Color.TRANSPARENT)
                }

                val params = binding.pageAction.layoutParams as ConstraintLayout.LayoutParams
                if (isLast) {
                    params.endToStart = ConstraintLayout.LayoutParams.UNSET
                    params.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                    params.topMargin = itemView.resources.displayMetrics.density.times(10f).toInt()
                } else {
                    params.endToEnd = ConstraintLayout.LayoutParams.UNSET
                    params.endToStart = binding.pageCounter.id
                    params.topMargin = 0
                }
                binding.pageAction.layoutParams = params
                binding.pageAction.setOnClickListener { onContinue(position, it) }
                binding.pageAction.contentDescription = if (isLast) {
                    binding.pageAction.text
                } else {
                    itemView.context.getString(R.string.moon_intro_next_hint, position + 2)
                }
            }
        }
    }

    companion object {
        const val EXTRA_REPLAY = "io.github.mooncam.app.extra.REPLAY_ONBOARDING"
    }
}
