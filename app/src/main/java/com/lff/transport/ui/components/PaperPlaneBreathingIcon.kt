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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 平面风格图标：外侧单圈紧凑向心呼吸圆点 + 中心经典浅蓝纸飞机
 * @param isAnimating 为 true 时播放单圈圆点向中心收束的循环呼吸动画
 * @param isTransitioning 为 true 时（启动/关闭过程中）播放 2 秒/圈的圆弧旋转加载动画
 */
@Composable
fun PaperPlaneBreathingIcon(
    isAnimating: Boolean,
    isTransitioning: Boolean = false,
    modifier: Modifier = Modifier
) {
    // 启停过渡中播放 2 秒/圈圆弧旋转；运行中播放呼吸圆点动画；静止态不启动动画以节省耗电
    val transitionAngle = if (isTransitioning) {
        val transition = rememberInfiniteTransition(label = "transition_arc_spin")
        val angle by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "transition_arc_angle"
        )
        angle
    } else {
        0f
    }

    val phase = if (!isTransitioning && isAnimating) {
        val transition = rememberInfiniteTransition(label = "flat_breathing_ring")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "inward_ring_phase"
        )
        animated
    } else {
        0f
    }

    val dotColor = Color(0xFF79B4E2)
    val planeLight = Color(0xFF8CC1EA)
    val planeMain = Color(0xFF64A6DE)
    val planeDeep = Color(0xFF4A89C4)

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val minDim = size.minDimension

        if (isTransitioning) {
            // 启动/关闭过渡中：外圈圆弧以 2 秒/圈顺时针旋转
            val arcRadius = minDim * 0.36f
            val strokeWidth = minDim * 0.036f
            val topLeft = Offset(cx - arcRadius, cy - arcRadius)
            val arcSize = Size(arcRadius * 2f, arcRadius * 2f)
            drawCircle(
                color = dotColor.copy(alpha = 0.22f),
                radius = arcRadius,
                center = Offset(cx, cy),
                style = Stroke(width = strokeWidth)
            )
            drawArc(
                color = planeMain,
                startAngle = transitionAngle - 90f,
                sweepAngle = 115f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        } else {
            val dotCount = 10
            // 单圈圆点更靠近中心，运行中向中心收束呼吸
            val p = if (isAnimating) phase else 0f
            val radius = minDim * (0.36f - 0.08f * p)
            val dotRadius = minDim * (0.032f - 0.007f * p)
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
        }

        // 中心经典平面浅蓝纸飞机
        val scale = (minDim / 108f) * 0.84f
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
