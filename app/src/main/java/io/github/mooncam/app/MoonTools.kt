package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** 小工具列表（列表式，后续工具往 TOOLS 里加一行即可）。 */
internal data class MoonTool(val id: String, val name: String, val desc: String)

internal object MoonToolsCatalog {
    val TOOLS = listOf(
        MoonTool("fill_light", "月光补光", "屏幕变柔光灯 · 自拍补光"),
    )
}

internal class MoonToolsPanel(context: Context, private val onOpen: (MoonTool) -> Unit) :
    FrameLayout(context) {
    private fun dp(n: Float) = (n * resources.displayMetrics.density).roundToInt()

    // 日间/夜间跟随外观（QA UI-03）：日间不再整屏黑块。
    private val optical = MoonOpticalChrome(context)

    init {
        setBackgroundColor(if (optical.day) 0xf2e6e6e6.toInt() else 0xf20a0a0c.toInt())
        isClickable = true
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24f), dp(72f), dp(24f), dp(140f))
        }
        column.addView(TextView(context).apply {
            text = context.recipeCopy("小工具"); textSize = 26f; setTextColor(optical.ink)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        column.addView(TextView(context).apply {
            text = context.recipeCopy("拍摄之外的小帮手"); textSize = 13f; setTextColor(optical.quiet)
            setPadding(0, dp(6f), 0, dp(22f))
        })
        MoonToolsCatalog.TOOLS.forEach { tool ->
            column.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(18f).toFloat()
                    setColor(if (optical.day) 0xffdedede.toInt() else 0xff1b1b1f.toInt())
                    setStroke(dp(1f), optical.edge)
                }
                setPadding(dp(20f), dp(18f), dp(20f), dp(18f))
                isClickable = true; isFocusable = true
                contentDescription = context.recipeCopy(tool.name)
                addView(TextView(context).apply {
                    text = context.recipeCopy(tool.name); textSize = 18f; setTextColor(optical.ink)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                addView(TextView(context).apply {
                    text = context.recipeCopy(tool.desc); textSize = 13f; setTextColor(optical.quiet)
                    setPadding(0, dp(4f), 0, 0)
                })
                setOnClickListener { onOpen(tool) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) })
        }
        column.addView(TextView(context).apply {
            text = context.recipeCopy("更多工具即将加入"); textSize = 13f; setTextColor(optical.quiet)
            gravity = Gravity.CENTER; setPadding(0, dp(14f), 0, 0)
        })
        addView(column, LayoutParams(-1, -1))
    }
}

/** 月光补光：全屏纯色发光，中央留前置预览窗（预览在覆盖层下方透出）。 */
internal class MoonFillLightView(
    context: Context,
    private val onShutter: () -> Unit,
    private val onClose: () -> Unit,
    private val onBrightness: (Float) -> Unit,
) : FrameLayout(context) {
    private fun dp(n: Float) = (n * resources.displayMetrics.density).roundToInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val windowRect = RectF()
    var fillColor: Int = PRESETS[0].second
        private set
    private val chips = mutableListOf<TextView>()

    init {
        isClickable = true
        setWillNotDraw(false)
        // 关闭
        addView(TextView(context).apply {
            text = "✕"; textSize = 20f; setTextColor(0xff222228.toInt()); gravity = Gravity.CENTER
            contentDescription = context.recipeCopy("关闭补光")
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(0xccffffff.toInt())
            }
            setOnClickListener { onClose() }
        }, LayoutParams(dp(48f), dp(48f), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(52f); marginEnd = dp(20f)
        })
        addView(TextView(context).apply {
            text = context.recipeCopy("月光补光"); textSize = 17f; setTextColor(0xff222228.toInt())
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(62f); marginStart = dp(24f)
        })
        // 底部控制区
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(10f), dp(20f), dp(28f))
        }
        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        PRESETS.forEachIndexed { index, (name, color) ->
            val chip = TextView(context).apply {
                text = context.recipeCopy(name); textSize = 12f; gravity = Gravity.CENTER
                setTextColor(0xff222228.toInt())
                contentDescription = context.recipeCopy(name)
                setOnClickListener { selectColor(color, index) }
            }
            chips += chip
            chipRow.addView(chip, LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                marginEnd = if (index < PRESETS.lastIndex) dp(6f) else 0
            })
        }
        controls.addView(chipRow)
        controls.addView(label(context.recipeCopy("色相")))
        controls.addView(SeekBar(context).apply {
            max = 360; progress = 0
            contentDescription = context.recipeCopy("自定义色相")
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) selectColor(Color.HSVToColor(floatArrayOf(p.toFloat(), 0.45f, 1f)), -1)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        controls.addView(label(context.recipeCopy("亮度")))
        controls.addView(SeekBar(context).apply {
            max = 80; progress = 80
            contentDescription = context.recipeCopy("补光亮度")
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onBrightness(0.2f + p / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        controls.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.WHITE)
                setStroke(dp(4f), 0xff222228.toInt())
            }
            contentDescription = context.recipeCopy("补光自拍快门")
            isClickable = true; isFocusable = true
            setOnClickListener { onShutter() }
        }, LinearLayout.LayoutParams(dp(72f), dp(72f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10f)
        })
        addView(controls, LayoutParams(-1, -2, Gravity.BOTTOM))
        selectColor(PRESETS[0].second, 0)
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = MoonI18n.tr(context, text); textSize = 12f; setTextColor(0xff33333a.toInt())
        setPadding(dp(4f), dp(8f), 0, 0)
    }

    private fun selectColor(color: Int, chipIndex: Int) {
        fillColor = color
        chips.forEachIndexed { i, chip ->
            val c = PRESETS[i].second
            chip.background = GradientDrawable().apply {
                cornerRadius = dp(22f).toFloat(); setColor(c)
                if (i == chipIndex) setStroke(dp(2f), 0xff222228.toInt())
                else setStroke(dp(1f), 0x33000000)
            }
            chip.typeface = if (i == chipIndex) android.graphics.Typeface.DEFAULT_BOLD
                else android.graphics.Typeface.DEFAULT
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = fillColor
        val w = width.toFloat(); val h = height.toFloat()
        val winW = w * 0.62f; val winH = h * 0.44f
        val left = (w - winW) / 2f; val top = h * 0.15f
        windowRect.set(left, top, left + winW, top + winH)
        // 四边发光区，中央透明透出预览
        canvas.drawRect(0f, 0f, w, top, paint)
        canvas.drawRect(0f, top + winH, w, h, paint)
        canvas.drawRect(0f, top, left, top + winH, paint)
        canvas.drawRect(left + winW, top, w, top + winH, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(2f).toFloat()
        paint.color = 0xccffffff.toInt()
        canvas.drawRoundRect(windowRect, dp(24f).toFloat(), dp(24f).toFloat(), paint)
        paint.style = Paint.Style.FILL
    }

    companion object {
        val PRESETS = listOf(
            "冷白" to 0xffffffff.toInt(),
            "奶杏" to 0xffffe8d6.toInt(),
            "蜜桃" to 0xffffd9c7.toInt(),
            "雾蓝" to 0xffd6e6ff.toInt(),
            "落日" to 0xffffbe98.toInt(),
            "少女粉" to 0xffffd1e3.toInt(),
            "薄荷" to 0xffd8f3dc.toInt(),
            "暖黄" to 0xffffefc2.toInt(),
        )
    }
}
