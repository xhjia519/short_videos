package com.xmax.videodownload.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import com.xmax.videodownload.R

/**
 * 自绘的胶囊开关。
 *
 * 不用 MaterialSwitch / SwitchCompat：它们在 Android 12 上会因为
 * `SwitchCompat.makeLayout()` 拿到 null 的 textOn/textOff 而抛 NPE
 * （StaticLayout 里对 null CharSequence 调 length()）。
 * 这里纯 Canvas 绘制，零依赖、零崩溃路径，顺带得到了 iOS 那种胶囊手感。
 */
class TogglePill @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val offTrack = Color.parseColor("#DED7DA")
    private val onTrack = ContextCompat.getColor(context, R.color.colorPrimary)

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var listener: ((Boolean) -> Unit)? = null

    var isChecked: Boolean = false
        private set

    init {
        isClickable = true
        isFocusable = true
    }

    fun setOnCheckedChangeListener(block: (Boolean) -> Unit) {
        listener = block
    }

    /** [notify] 为 false 时用于初始化回填，不会回调监听器。 */
    fun setChecked(value: Boolean, notify: Boolean = false) {
        if (isChecked == value) {
            animateTo(if (value) 1f else 0f)
            return
        }
        isChecked = value
        animateTo(if (value) 1f else 0f)
        if (notify) {
            listener?.invoke(value)
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    fun toggle() = setChecked(!isChecked, notify = true)

    private fun animateTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultWidth = (52 * density).toInt()
        val defaultHeight = (32 * density).toInt()
        setMeasuredDimension(
            resolveSize(defaultWidth, widthMeasureSpec),
            resolveSize(defaultHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val radius = h * 0.36f
        val edge = (h - radius * 2f) / 2f
        val corner = h / 2f

        trackPaint.color = blend(offTrack, onTrack, progress)
        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, trackPaint)

        val travel = w - (edge + radius) * 2f
        val centerX = edge + radius + progress * travel
        canvas.drawCircle(centerX, h / 2f, radius, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.93f).scaleY(0.93f)
                    .setDuration(90)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                return true
            }

            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f)
                    .setDuration(260)
                    .setInterpolator(OvershootInterpolator(2.4f))
                    .start()
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f)
                    .setDuration(200)
                    .setInterpolator(OvershootInterpolator(1.8f))
                    .start()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        toggle()
        return true
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt()
        return Color.rgb(r, g, b)
    }
}
