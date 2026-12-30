package com.lff.transport.ui.homepage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lff.transport.data.model.NetworkMode
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.service.TransportServiceController
import com.lff.transport.ui.components.PaperPlaneBreathingIcon

/**
 * 主页：巨大的启动/停止按钮与服务运行状态展示
 */
@Composable
fun HomePage(
    runtimeState: ServiceRuntimeState,
    settings: AppSettings,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isBusy = runtimeState.isTransitioning

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 上方弹性占位，使大按钮位置在所有状态下保持固定
        Spacer(modifier = Modifier.weight(0.85f))

        // 平面风格大尺寸圆形启动/停止按钮（启停过渡中在按钮外边框处展示 2 秒/圈的旋转圆弧）
        Box(
            modifier = Modifier.size(196.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = CircleShape,
                color = if (runtimeState.isRunning) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                border = if (runtimeState.isRunning) {
                    BorderStroke(1.5.dp, Color(0xFF9AC7EA))
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                },
                enabled = !isBusy,
                onClick = {
                    if (isBusy || runtimeState.isTransitioning || TransportServiceController.state.value.isTransitioning) {
                        return@Surface
                    }
                    if (runtimeState.isRunning) {
                        TransportServiceController.stopService(context)
                    } else {
                        TransportServiceController.startService(context)
                    }
                }
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    PaperPlaneBreathingIcon(
                        isAnimating = runtimeState.isRunning && !runtimeState.isPaused && !isBusy,
                        modifier = Modifier.size(152.dp)
                    )
                }
            }

            if (isBusy) {
                val spinTransition = rememberInfiniteTransition(label = "button_border_arc_spin")
                val spinAngle by spinTransition.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 2000, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart
                    ),
                    label = "button_border_arc_angle"
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 2.5.dp.toPx()
                    val inset = strokePx / 2f
                    drawArc(
                        color = Color(0xFF64A6DE),
                        startAngle = spinAngle - 90f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - strokePx, size.height - strokePx),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                }
            }
        }

        // 剩余内容统一在大按钮下方固定区域内自上而下排列，避免内容高度变化导致大按钮移位
        Column(
            modifier = Modifier
                .weight(1.15f)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = when {
                    runtimeState.isTransitioning && runtimeState.isRunning -> "正在停止..."
                    runtimeState.isTransitioning -> "正在启动..."
                    runtimeState.isRunning -> "点击停止"
                    else -> "点击启动"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(32.dp))

            // 服务运行状态展示区
            if (runtimeState.isTransitioning) {
                Spacer(modifier = Modifier.height(24.dp))
            } else if (runtimeState.isRunning && runtimeState.isPaused) {
                Text(
                    text = "服务暂停中，将电脑连接热点自动恢复",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )
            } else if (runtimeState.isRunning) {
                Text(
                    text = if (settings.networkMode == NetworkMode.WIFI) "Wi-Fi 共享中" else "热点共享中",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(10.dp))
                listOf(runtimeState.mappingAddress, runtimeState.fallbackAddress)
                    .filter { it.isNotBlank() }.distinct().forEach { address ->
                        AddressButton(address)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
            } else {
                Text(
                    text = "服务未运行",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (runtimeState.statusMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = runtimeState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun AddressButton(address: String) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier.clickable {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Transport", address))
            Toast.makeText(context, "已复制映射地址", Toast.LENGTH_SHORT).show()
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = address,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = "复制地址",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}
