package com.separ.mhyscanner.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.separ.mhyscanner.BuildConfig
import com.separ.mhyscanner.data.AccountStore
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(accountStore: AccountStore) {
    val context = LocalContext.current
    val settings by accountStore.settings.collectAsState()

    var biliCookie by remember(settings.biliCookie) { mutableStateOf(settings.biliCookie) }
    var douyinCookie by remember(settings.douyinCookie) { mutableStateOf(settings.douyinCookie) }
    var delayInput by remember(settings.scanDelayMs) { mutableStateOf(settings.scanDelayMs.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("解码与识别性能", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                SettingSwitchRow(
                    title = "自动确认登录",
                    summary = "捕获登录二维码后立即自动完成二次确认",
                    checked = settings.autoLogin,
                    onCheckedChange = { v -> accountStore.updateSettings { it.copy(autoLogin = v) } }
                )

                HorizontalDivider()

                SettingSwitchRow(
                    title = "可选画面预览",
                    summary = "默认关闭实现零额外渲染开销；开启后约 2fps 显示灰度帧",
                    checked = settings.previewEnabled,
                    onCheckedChange = { v -> accountStore.updateSettings { it.copy(previewEnabled = v) } }
                )

                HorizontalDivider()

                SettingSwitchRow(
                    title = "增强识别模式 (TRY_HARDER)",
                    summary = "模糊或小尺寸二维码识别率更高，但单帧耗时略有增加",
                    checked = settings.tryHarder,
                    onCheckedChange = { v -> accountStore.updateSettings { it.copy(tryHarder = v) } }
                )

                HorizontalDivider()

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("最大扫码频率", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${settings.maxScanFps} FPS",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Slider(
                        value = settings.maxScanFps.toFloat(),
                        onValueChange = { v ->
                            accountStore.updateSettings { it.copy(maxScanFps = v.roundToInt().coerceIn(2, 20)) }
                        },
                        valueRange = 2f..20f,
                        steps = 17
                    )
                    Text(
                        "建议 8–12 FPS：兼顾抢码响应速度与低发热",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("扫码延迟 (捕获后等待时间)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = if (settings.scanDelayMs == 0) "0 ms (立即)" else "${settings.scanDelayMs} ms",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    OutlinedTextField(
                        value = delayInput,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(5)
                            delayInput = digits
                            val parsed = (digits.toIntOrNull() ?: 0).coerceIn(0, 10_000)
                            accountStore.updateSettings { it.copy(scanDelayMs = parsed) }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("自定义延迟毫秒 (0–10000)") },
                        suffix = { Text("ms") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(listOf(0, 200, 500, 1000, 2000)) { preset ->
                            FilterChip(
                                selected = settings.scanDelayMs == preset,
                                onClick = {
                                    delayInput = preset.toString()
                                    accountStore.updateSettings { it.copy(scanDelayMs = preset) }
                                },
                                label = { Text("${preset}ms", fontSize = 12.sp) }
                            )
                        }
                    }
                    Text(
                        "捕获游戏二维码后等待该毫秒数再发起扫码请求；0ms 为零延迟立即抢码",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("直播平台 Cookie（防风控 / 断流）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "留空时将匿名请求或自动获取临时 ttwid；若遇平台风控或清晰度受限，可粘贴浏览器网页端 Cookie。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = biliCookie,
                    onValueChange = { biliCookie = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text("B 站直播 Cookie（可选，如 SESSDATA=...）") }
                )

                OutlinedTextField(
                    value = douyinCookie,
                    onValueChange = { douyinCookie = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text("抖音直播 Cookie（可选，如 ttwid=...）") }
                )

                Button(
                    onClick = {
                        accountStore.updateSettings {
                            it.copy(
                                biliCookie = biliCookie.trim(),
                                douyinCookie = douyinCookie.trim()
                            )
                        }
                        Toast.makeText(context, "已保存平台 Cookie", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("保存平台 Cookie")
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("关于 MhyLiveScanner", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "版本 v${BuildConfig.VERSION_NAME} · 纯原生 Kotlin + MediaCodec 硬件解码 + ZXing Y-Plane 直扫",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "协议参考自 DSVVA/MHY_Scanner（仅官服直播流抢码精简移植版）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Device ID: ${settings.deviceId}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
