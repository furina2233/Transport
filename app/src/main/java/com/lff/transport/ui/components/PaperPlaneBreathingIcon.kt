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
 * 浅蓝色纸飞机与外圈向中心呼吸圆点图标
 * @param isAnimating 为 true 时播放向中心收束的循环呼吸动画
 */
@Composable
fun PaperPlaneBreathingIcon(
    isAnimating: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "breathing_dots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inward_phase"
    )

    val planeLight = Color(0xFF81D4FA)
    val planeMain = Color(0xFF4FC3F7)
    val planeDeep = Color(0xFF29B6F6)

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val minDim = size.minDimension
        val dotCount = 12

        // 绘制两层向中心呼吸的圆点环（方向：外 -> 内）
        val waves = if (isAnimating) listOf(phase, (phase + 0.5f) % 1f) else listOf(0.15f, 0.65f)
        for (p in waves) {
            // p 从 0 -> 1 表示圆点由外缘向中心移动
            val radius = minDim * (0.46f - 0.14f * p)
            val dotRadius = minDim * (0.028f - 0.008f * p)
            val alpha = when {
                !isAnimating -> if (p < 0.5f) 0.45f else 0.8f
                p < 0.25f -> (p / 0.25f) * 0.85f
                else -> (1f - (p - 0.25f) / 0.75f) * 0.85f
            }.coerceIn(0f, 1f)

            for (i in 0 until dotCount) {
                val angle = (2.0 * PI * i / dotCount) - PI / 2.0
                val x = cx + (radius * cos(angle)).toFloat()
                val y = cy + (radius * sin(angle)).toFloat()
                drawCircle(
                    color = planeMain.copy(alpha = alpha),
                    radius = dotRadius,
                    center = Offset(x, y)
                )
            }
        }

        // 中心浅蓝色纸飞机
        val scale = minDim / 108f
        val upperWing = Path().apply {
            moveTo(cx + (73.5f - 54f) * scale, cy + (35.5f - 54f) * scale)
            lineTo(cx + (33.5f - 54f) * scale, cy + (51.2f - 54f) * scale)
            lineTo(cx + (48.2f - 54f) * scale, cy + (57.4f - 54f) * scale)
            close()
        }
        val mainBody = Path().apply {
            moveTo(cx + (73.5f - 54f) * scale, cy + (35.5f - 54f) * scale)
            lineTo(cx + (48.2f - 54f) * scale, cy + (57.4f - 54f) * scale)
            lineTo(cx + (52.6f - 54f) * scale, cy + (59.4f - 54f) * scale)
            lineTo(cx + (65.8f - 54f) * scale, cy + (65.2f - 54f) * scale)
            close()
        }
        val innerFold = Path().apply {
            moveTo(cx + (48.2f - 54f) * scale, cy + (57.4f - 54f) * scale)
            lineTo(cx + (51.4f - 54f) * scale, cy + (71.2f - 54f) * scale)
            lineTo(cx + (58.4f - 54f) * scale, cy + (62.0f - 54f) * scale)
            lineTo(cx + (52.6f - 54f) * scale, cy + (59.4f - 54f) * scale)
            close()
        }

        drawPath(mainBody, color = planeMain)
        drawPath(upperWing, color = planeLight)
        drawPath(innerFold, color = planeDeep)
    }
}
