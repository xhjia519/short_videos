package com.xmax.videodownload.ui

import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.google.android.material.button.MaterialButton

/**
 * 带「阻尼感」的按钮。
 *
 * 按下时用快速曲线缩到 96% 并触发一次轻触反馈，松手后用过冲曲线弹回原尺寸，
 * 模拟实体按键的行程与回弹；快速连点时动画会先取消再重播，避免叠加放大。
 */
class DampedButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialButtonStyle
) : MaterialButton(context, attrs, defStyleAttr) {

    private val pressCurve = DecelerateInterpolator()
    private val releaseCurve = OvershootInterpolator(2.4f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (isEnabled) {
                animate().cancel()
                animate()
                    .scaleX(PRESS_SCALE)
                    .scaleY(PRESS_SCALE)
                    .setDuration(90L)
                    .setInterpolator(pressCurve)
                    .start()
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(280L)
                    .setInterpolator(releaseCurve)
                    .start()
            }
        }
        return super.onTouchEvent(event)
    }

    private companion object {
        const val PRESS_SCALE = 0.955f
    }
}
