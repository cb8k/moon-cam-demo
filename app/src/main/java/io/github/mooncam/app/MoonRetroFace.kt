package io.github.mooncam.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable

internal object MoonRetroMaterial {
    fun palette(context: Context) = MoonRetroPalette.of(MoonAppearance.isDay(context))
    private var leather: Bitmap? = null
    fun grain(context: Context): BitmapShader {
        val bitmap = leather ?: BitmapFactory.decodeResource(context.resources, R.drawable.moon_leather_pebble)
            .also { leather = it }
        return BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            val scale = (context.resources.displayMetrics.density * .57f).coerceAtLeast(.65f)
            setLocalMatrix(Matrix().apply { setScale(scale, scale) })
        }
    }
    fun plate(edge: Float, selected: Boolean = false, palette: MoonRetroPalette): RippleDrawable {
        val colors = if (selected) intArrayOf(palette.selectedStart, palette.selectedEnd)
            else intArrayOf(palette.plateStart, palette.plateEnd)
        val shell = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = edge
            setStroke(1, if (selected) palette.accent else palette.outline)
        }
        return RippleDrawable(ColorStateList.valueOf(if (palette.day) 0x22774422 else 0x35f5ce8b), shell, null)
    }
    fun metal(radius: Float, palette: MoonRetroPalette, modelTone: Int) = object : android.graphics.drawable.Drawable() {
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        private val r=RectF()
        private var surface: LinearGradient? = null
        override fun onBoundsChange(bounds: Rect) {
            r.set(bounds)
            if(bounds.height()>0) surface=LinearGradient(0f,r.top,0f,r.bottom,
                palette.metal(modelTone),
                floatArrayOf(0f,.10f,.83f,1f),Shader.TileMode.CLAMP)
        }
        override fun draw(canvas: Canvas) {
            p.shader=surface;canvas.drawRoundRect(r,radius,radius,p);p.shader=null
            p.strokeWidth=1f
            p.color=palette.highlights
            canvas.drawLine(r.left+radius,r.top+1,r.right-radius,r.top+1,p)
            p.color=palette.outline
            canvas.drawLine(r.left+radius,r.bottom-1,r.right-radius,r.bottom-1,p)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity()=PixelFormat.TRANSLUCENT
    }
    fun swatch(context: Context, modelTone: Int = 0xff2d2a26.toInt(),
        stock: RetroSurface = RetroSurface.LEATHER) = object : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val palette = palette(context)
        private val texture = grain(context)
        private var background: LinearGradient? = null
        override fun onBoundsChange(bounds: Rect) {
            if (bounds.height() > 0) background = LinearGradient(0f, bounds.top.toFloat(), 0f,
                bounds.bottom.toFloat(), if (stock == RetroSurface.METAL) palette.metal(modelTone)
                else palette.shell(modelTone), null, Shader.TileMode.CLAMP)
        }
        override fun draw(canvas: Canvas) {
            p.color = palette.shellMid; p.shader = background
            canvas.drawRect(bounds, p)
            p.shader = texture
            p.alpha = when (stock) {
                RetroSurface.LEATHER -> if (palette.day) 178 else 235
                RetroSurface.METAL -> 30
                RetroSurface.PAPER -> 92
                RetroSurface.PLASTIC -> 52
            }
            canvas.drawRect(bounds, p)
            p.shader = null; p.alpha = 255
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.OPAQUE
    }
}

