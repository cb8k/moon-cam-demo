package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/** Reuse editorial cover art, with an unobtrusive mechanical red registration mark. */
class OnboardingArtworkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {
    private val density = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 245, 245) }
    private var lastArtwork = 0

    init {
        scaleType = ScaleType.FIT_CENTER
    }

    fun showArtwork(artwork: Int) {
        if (lastArtwork == artwork) return
        lastArtwork = artwork
        setImageResource(artwork)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // ScrollView first measures natural content height. Contribute no intrinsic image
        // height, so copy wins space. Its fillViewport pass gives art only the remainder.
        val heightSpec = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            heightMeasureSpec
        } else {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)
        }
        super.onMeasure(widthMeasureSpec, heightSpec)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (height > 24f * density && width > 24f * density) {
            canvas.drawCircle(width - 12f * density, 12f * density, 3.5f * density, ink)
        }
    }
}
