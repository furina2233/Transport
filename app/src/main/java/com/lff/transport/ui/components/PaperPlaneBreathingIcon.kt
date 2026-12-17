package com.lff.transport.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 平面风格图标：外侧单圈向中心呼吸圆点 + 中心折纸风格浅蓝纸飞机
 * @param isAnimating 为 true 时播放单圈圆点向中心收束的循环呼吸动画
 */
@Composable
fun PaperPlaneBreathingIcon(
    isAnimating: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "flat_breathing_ring")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inward_ring_phase"
    )

    val dotColor = Color(0xFF79B4E2)
    val planeLeftColor = Color(0xFF64A6DE)
    val planeRightColor = Color(0xFF4A89C4)

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val minDim = size.minDimension
        val dotCount = 10

        // 单圈圆点：运行中由外向中心收束呼吸，未运行时静态停留在外圈
        val p = if (isAnimating) phase else 0f
        val radius = minDim * (0.41f - 0.10f * p)
        val dotRadius = minDim * (0.036f - 0.008f * p)
        val alpha = when {
            !isAnimating -> 0.92f
            p < 0.2f -> 0.45f + (p / 0.2f) * 0.5f
            else -> (1f - (p - 0.2f) / 0.8f).coerceAtLeast(0.15f)
        }

        for (i in 0 until dotCount) {
            val angle = (2.0 * PI * i / dotCount) - PI / 2.0
            val x = cx + (radius * cos(angle)).toFloat()
            val y = cy + (radius * sin(angle)).toFloat()
            drawCircle(
                color = dotColor.copy(alpha = alpha),
                radius = dotRadius,
                center = Offset(x, y)
            )
        }

        // 中心平面折纸风格纸飞机（略微右倾，尾部 V 形折角）
        val scale = minDim / 108f
        val leftWing = Path().apply {
            moveTo(cx + (57.5f - 54f) * scale, cy + (35.5f - 54f) * scale)
            lineTo(cx + (38.5f - 54f) * scale, cy + (69.5f - 54f) * scale)
            lineTo(cx + (53.5f - 54f) * scale, cy + (62.5f - 54f) * scale)
            close()
        }
        val rightWing = Path().apply {
            moveTo(cx + (57.5f - 54f) * scale, cy + (35.5f - 54f) * scale)
            lineTo(cx + (53.5f - 54f) * scale, cy + (62.5f - 54f) * scale)
            lineTo(cx + (66.5f - 54f) * scale, cy + (69.5f - 54f) * scale)
            close()
        }

        drawPath(leftWing, color = planeLeftColor)
        drawPath(rightWing, color = planeRightColor)
    }
}
