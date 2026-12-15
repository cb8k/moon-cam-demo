package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/** A continuous backplate; models are imaging profiles, not separate view hierarchies. */
internal class MoonCameraShell(context: Context) : FrameLayout(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val metal = Rect()
    private val edge = RectF()
    private val window = Rect()
    private val printDestination = Rect()
    private var metalShader: LinearGradient? = null
    private var metalShaderBottom = 0
    private var metalShaderPalette: MoonRetroPalette? = null
    private var metalShaderTone = 0
    private val badge = TextView(context).apply {
        textSize = 12f
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        setPadding(dp(5),0,dp(5),0)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setOnClickListener { openProfiles() }
    }
    private var palette = MoonRetroMaterial.palette(context)
    private var material = MoonRetroMaterial.swatch(context)
    private var profile = RetroCameraBody.FILM_35
    private var printed: Bitmap? = null
    private var printTime = 0L
    var openProfiles: () -> Unit = {}

    init {
        setWillNotDraw(false)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(badge,LayoutParams(dp(90),dp(48)))
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    fun setControlRotation(degrees: Float) { badge.rotation = degrees }

    fun position(area: Rect, aspect: Float): Rect {
        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val inner = RetroFaceGeometry.backplateWindow(
            RetroFaceGeometry.Slot(area.left,area.top,area.width(),area.height()),wide,aspect)
            ?: return Rect()
        return Rect(inner.x,inner.y,inner.right,inner.bottom)
    }
    fun bind(body: RetroCameraBody, area: Rect, aspect: Float, headerBottom: Int, recording: Boolean, rootX: Int, rootY: Int, compact: Boolean) {
        val target=MoonRetroMaterial.palette(context)
        if(target!=palette) {
            palette=target
            material=MoonRetroMaterial.swatch(context)
        }
        if(profile!=body) printed=null
        profile=body
        window.set(position(area,aspect))
        if(!window.isEmpty) window.offset(-rootX,-rootY)
        metal.set(0,0,width,(headerBottom-rootY).coerceIn(0,height))
        val lp=badge.layoutParams as LayoutParams
        val left=(window.left-dp(2)).coerceAtLeast(area.left-rootX)
        val top=window.bottom+dp(5)
        val badgeWidth=dp(if(compact) 53 else 90)
        if(lp.leftMargin!=left || lp.topMargin!=top || lp.width!=badgeWidth) {
            lp.width=badgeWidth
            lp.leftMargin=left
            lp.topMargin=top
            badge.layoutParams=lp
        }
        badge.visibility=if(window.isEmpty || recording) GONE else VISIBLE
        val text=if(compact) body.plate else "${body.plate} · 机身预设"
        if(badge.text!=text) badge.text=text
        badge.contentDescription="选择机身，当前 ${body.plate}"
        badge.setTextColor(palette.ink)
        invalidate()
    }
    private fun topPlateShader(bottom: Int): LinearGradient? {
        if (bottom <= 0) return null
        val tone=androidx.core.graphics.ColorUtils.blendARGB(0xff303133.toInt(),profile.shell,.26f)
        if (metalShaderBottom != bottom || metalShaderPalette != palette || metalShaderTone != tone || metalShader == null) {
            metalShader = LinearGradient(
                0f, 0f, 0f, bottom.toFloat(), palette.metal(tone),
                floatArrayOf(0f,.12f,.83f,1f), Shader.TileMode.CLAMP
            )
            metalShaderBottom = bottom
            metalShaderPalette = palette
            metalShaderTone = tone
        }
        return metalShader
    }

    fun savedPhoto(photo: Bitmap?) {
        printed=photo.takeIf { android.animation.ValueAnimator.areAnimatorsEnabled() }
        printTime=SystemClock.uptimeMillis()
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        if(!window.isEmpty) canvas.clipOutRect(window)
        material.setBounds(0,0,width,height)
        material.draw(canvas)
        if(!metal.isEmpty) {
            paint.shader=topPlateShader(metal.bottom)
            canvas.drawRect(metal,paint)
            paint.shader=null
        }
        if(!window.isEmpty) {
            edge.set(window.left-dp(4).toFloat(), window.top-dp(4).toFloat(),
                window.right+dp(4).toFloat(),window.bottom+dp(4).toFloat())
            paint.color=palette.outline
            canvas.drawRoundRect(edge,dp(9).toFloat(),dp(9).toFloat(),paint)
            paint.color=Color.BLACK
            canvas.drawRect(window.left-dp(2).toFloat(),window.top-dp(2).toFloat(),
                window.right+dp(2).toFloat(),window.bottom+dp(2).toFloat(),paint)
        }
        canvas.restore()
        if (profile==RetroCameraBody.INSTANT) printed?.let {
            val ms=SystemClock.uptimeMillis()-printTime
            if(ms<950 && !window.isEmpty && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                val w=window.width()*.56f
                val x=window.exactCenterX()-w/2
                val y=window.top+min(1f,ms/310f)*dp(34)
                printDestination.set(x.toInt(),y.toInt(),(x+w).toInt(),(y+w).toInt())
                paint.color=0xffeee8dc.toInt()
                canvas.drawRect((x-dp(5)),(y-dp(5)),(x+w+dp(5)),(y+w+dp(14)),paint)
                canvas.drawBitmap(it,null,printDestination,paint)
                postInvalidateOnAnimation()
            } else printed=null
        }
    }
}
