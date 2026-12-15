package io.github.mooncam.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.text.TextUtils
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

class MoonModeStrip @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context,attrs) {
    var chooseMode: ((Int) -> Unit)? = null
    var allowDrag: () -> Boolean = { true }
    private var selected = 0
    private var position = 0f
    private var dragBase: Float? = null
    private var motion: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var intercepted = false
    private var singlePointer = true
    private var slotWidthPx = 1
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private val density get()=resources.displayMetrics.density
    private fun dp(n:Float)=n*density
    // Keep the existing swipe commit distance independent of visual slot spacing.
    private fun gestureStep()=(width*.285f).coerceIn(dp(43f),dp(108f))
    private val selectionMarker = RectF()
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=0xfff0c079.toInt() }
    private var palette: MoonRetroPalette? = null

    internal fun setPalette(value: MoonRetroPalette?) {
        if (palette == value) return
        palette = value
        ink.color = value?.accent ?: 0xfff0c079.toInt()
        invalidate()
        if (isLaidOut) render()
    }

    private val children by lazy {
        mapOf(-1 to findViewById<TextView>(R.id.colorLookButton),
            0 to findViewById<TextView>(R.id.blackAndWhiteLookButton),
            1 to findViewById<TextView>(R.id.portraitLookButton))
    }

    init { setWillNotDraw(false);clipChildren=true }

    override fun onMeasure(w:Int,h:Int) {
        setMeasuredDimension(MeasureSpec.getSize(w),MeasureSpec.getSize(h))
        val content = children.values.maxOf { label ->
            ceil(label.paint.measureText(label.text.toString().replace(' ',' ')) + dp(14f)).toInt()
        }
        slotWidthPx = MoonModeMotion.slotWidth(measuredWidth,dp(48f).roundToInt(),dp(73f).roundToInt(),content)
        children.values.forEach {
            it.measure(MeasureSpec.makeMeasureSpec(slotWidthPx,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(measuredHeight,MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        children.forEach { (mode,child) ->
            val center=MoonModeMotion.slotCenter(mode.toFloat(),width,slotWidthPx)
            val x=(center-child.measuredWidth/2f).roundToInt()
            child.layout(x,0,x+child.measuredWidth,height)
        }
        render()
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val x=MoonModeMotion.slotCenter(position,width,slotWidthPx)
        val between=(abs(position-position.roundToInt())*2f).coerceIn(0f,1f)
        val half=dp(5.5f+4.5f*between)
        selectionMarker.set(x-half,dp(5f),x+half,dp(8f))
        canvas.drawRoundRect(selectionMarker,dp(1.5f),dp(1.5f),ink)
    }

    internal fun setMode(next:Int, animate:Boolean) {
        val target=next.coerceIn(-1,1)
        selected=target
        dragBase=null
        children.forEach { (mode,label) ->
            label.setSingleLine(true)
            label.ellipsize=TextUtils.TruncateAt.END
            label.isSelected=mode==selected
            label.setTypeface(null, if(mode==selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            label.contentDescription = if (mode == selected) context.getString(R.string.moon_current_mode, label.text) else label.text
        }
        motion?.cancel()
        motion=null
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !isLaidOut || abs(position-target)<.002f) {
            position=target.toFloat();render();return
        }
        motion=ValueAnimator.ofFloat(position,target.toFloat()).apply {
            duration=155
            interpolator=DecelerateInterpolator(1.65f)
            addUpdateListener{position=it.animatedValue as Float; render()}
            start()
        }
    }
    internal fun followFinger(origin:Int, distance:Float) {
        motion?.cancel()
        motion=null
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val base=dragBase ?: position.also { dragBase=it }
        val spacing=gestureStep()
        position=MoonModeMotion.drag(origin,distance+(base-origin)*spacing,spacing)
        render()
    }
    internal fun released(origin:Int, distance:Float, cancelled:Boolean=false):Int =
        MoonModeMotion.settle(origin,distance,gestureStep(),cancelled)

    private fun render() {
        children.forEach { (mode,child) ->
            val near=(1f-abs(position-mode)).coerceIn(0f,1f)
            child.alpha=.78f+.22f*near
            child.setTextColor(palette?.let {
                androidx.core.graphics.ColorUtils.blendARGB(it.ink,it.accent,near)
            } ?: Color.rgb(255,(255-31*near).toInt(),(255-92*near).toInt()))
        }
        invalidate()
    }

    override fun onInterceptTouchEvent(e:MotionEvent):Boolean {
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {downX=e.x;downY=e.y;intercepted=false;singlePointer=true}
            MotionEvent.ACTION_POINTER_DOWN -> singlePointer=false
            MotionEvent.ACTION_MOVE -> {
                val dx=e.x-downX
                if(singlePointer && e.pointerCount==1 && allowDrag() && abs(dx)>slop && abs(dx)>abs(e.y-downY)*1.35f) {
                    intercepted=true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    followFinger(selected,dx)
                    return true
                }
            }
        }
        return false
    }
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if (!intercepted) return super.onTouchEvent(e)
        when(e.actionMasked) {
            MotionEvent.ACTION_MOVE -> followFinger(selected,e.x-downX)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                intercepted=false
                singlePointer=false
                parent?.requestDisallowInterceptTouchEvent(false)
                setMode(selected,true)
            }
            MotionEvent.ACTION_UP -> {
                val dx=e.x-downX
                val target=released(selected,dx,!singlePointer || abs(dx)<abs(e.y-downY)*1.35f)
                intercepted=false
                parent?.requestDisallowInterceptTouchEvent(false)
                if(allowDrag()&&target!=selected) chooseMode?.invoke(target) else setMode(selected,true)
            }
        }
        return true
    }
    override fun onDetachedFromWindow(){
        motion?.cancel();motion=null
        super.onDetachedFromWindow()
    }
}

class MoonFrameBadge @JvmOverloads constructor(context:Context, attrs:AttributeSet?=null) :
    androidx.appcompat.widget.AppCompatTextView(context,attrs) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=0xd9ffffff.toInt();style=Paint.Style.STROKE
        strokeWidth=resources.displayMetrics.density
    }
    override fun onDraw(canvas:Canvas) {
        val d=resources.displayMetrics.density
        val lx=width*.5f
        val ly=height*.5f
        val halfW=(paint.measureText(text.toString())/2f+6f*d).coerceAtMost((width-8f*d).coerceAtLeast(0f)/2)
        val halfH=(textSize*.60f+3f*d).coerceAtMost(height*.34f)
        if(halfW>0f&&halfH>0f) canvas.drawRoundRect(lx-halfW,ly-halfH,lx+halfW,ly+halfH,3f*d,3f*d,pen)
        super.onDraw(canvas)
    }
}
