package com.separ.mhyscanner.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.model.LivePlatform
import com.separ.mhyscanner.model.LogLevel
import com.separ.mhyscanner.model.ScannerState
import com.separ.mhyscanner.service.ScannerController

@Composable
fun HomeMonitorScreen(
    accountStore: AccountStore,
    controller: ScannerController,
    onGoToAccounts: () -> Unit
) {
    val accounts by accountStore.accounts.collectAsState()
    val settings by accountStore.settings.collectAsState()
    val state by controller.state.collectAsState()
    val stats by controller.stats.collectAsState()
    val previewBitmap by controller.previewBitmap.collectAsState()
    val logs by controller.logs.collectAsState()

    var selectedPlatform by remember(settings.lastPlatform) { mutableStateOf(settings.lastPlatform) }
    var roomInput by remember(settings.lastRoomId) { mutableStateOf(settings.lastRoomId) }
    var accountMenuExpanded by remember { mutableStateOf(false) }

    val selectedAccount = remember(accounts, settings.selectedAccountUid) {
        accounts.firstOrNull { it.uid == settings.selectedAccountUid } ?: accounts.firstOrNull()
    }
    val isRunning = state is ScannerState.Connecting || state is ScannerState.Monitoring

    // Manual login confirm dialog
    if (state is ScannerState.PendingConfirm) {
        val pending = (state as ScannerState.PendingConfirm).pending
        AlertDialog(
            onDismissRequest = {},
            title = { Text("确认抢码登录") },
            text = {
                Text(
                    "已捕获并锁定 ${pending.gameType.displayName} 登录二维码！\n\n" +
                        "使用账号：${pending.account.nickname} (UID ${pending.account.uid})\n" +
                        "是否立即确认登录？"
                )
            },
            confirmButton = {
                Button(onClick = { controller.confirmPendingLogin() }) {
                    Text("确认登录")
                }
            },
            dismissButton = {
                TextButton(onClick = { controller.cancelPendingLogin() }) {
                    Text("取消")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Account Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (accounts.isEmpty()) onGoToAccounts() else accountMenuExpanded = true
                    }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "当前官服账号",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(2.dp))
                    if (selectedAccount != null) {
                        Text(
                            text = selectedAccount.nickname +
                                if (selectedAccount.note.isNotBlank()) " (${selectedAccount.note})" else "",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "UID: ${selectedAccount.uid}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "尚未添加账号，点此前往添加",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Box {
                    TextButton(
                        onClick = {
                            if (accounts.isEmpty()) onGoToAccounts() else accountMenuExpanded = true
                        },
                        enabled = !isRunning
                    ) {
                        Text(if (accounts.isEmpty()) "去添加" else "切换")
                    }
                    DropdownMenu(
                        expanded = accountMenuExpanded,
                        onDismissRequest = { accountMenuExpanded = false }
                    ) {
                        accounts.forEach { acc ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${acc.nickname} (${acc.uid})" +
                                            if (acc.note.isNotBlank()) " · ${acc.note}" else ""
                                    )
                                },
                                onClick = {
                                    accountStore.selectAccount(acc.uid)
                                    accountMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        // 2. Live Stream Input & Controls Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "直播间监听",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LivePlatform.entries.forEach { plat ->
                        FilterChip(
                            selected = selectedPlatform == plat,
                            onClick = { if (!isRunning) selectedPlatform = plat },
                            label = { Text(plat.displayName, fontSize = 13.sp) },
                            enabled = !isRunning
                        )
                    }
                }

                OutlinedTextField(
                    value = roomInput,
                    onValueChange = { roomInput = it },
                    enabled = !isRunning,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            when (selectedPlatform) {
                                LivePlatform.BILIBILI -> "B 站直播间 RID（纯数字）"
                                LivePlatform.DOUYIN -> "抖音直播间 RID（网址末尾数字）"
                                LivePlatform.DIRECT_FLV -> "HTTP-FLV 完整直链 URL"
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            when (selectedPlatform) {
                                LivePlatform.BILIBILI -> "例如 21452505"
                                LivePlatform.DOUYIN -> "例如 262229562462"
                                LivePlatform.DIRECT_FLV -> "https://.../live.flv"
                            }
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (selectedPlatform == LivePlatform.DIRECT_FLV) {
                            KeyboardType.Uri
                        } else {
                            KeyboardType.Number
                        }
                    )
                )

                // Quick Toggles: Auto-login & Optional Preview Frame
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动确认登录", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "识别后直接确认，跳过弹窗抢最快速度",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoLogin,
                        onCheckedChange = { checked ->
                            accountStore.updateSettings { it.copy(autoLogin = checked) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (settings.previewEnabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text("画面预览（可选）", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "默认关闭省电降延迟；开启后约 2fps 显示灰度帧",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = settings.previewEnabled,
                        onCheckedChange = { checked ->
                            accountStore.updateSettings { it.copy(previewEnabled = checked) }
                        }
                    )
                }

                // Start / Stop primary action button
                Button(
                    onClick = {
                        if (isRunning) {
                            controller.stopMonitoring()
                        } else {
                            controller.startMonitoring(selectedPlatform, roomInput)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = if (isRunning) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    }
                ) {
                    Icon(
                        imageVector = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when (state) {
                            is ScannerState.Connecting -> "连接中（点击取消）"
                            is ScannerState.Monitoring -> "停止监听直播间"
                            else -> "开始监听抢码"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 3. Status & Stats Banner
        StatusBannerCard(
            state = state,
            stats = stats,
            onDismiss = { controller.dismissResultState() }
        )

        // 4. Optional Preview Frame Card (only shown when toggle is ON)
        if (settings.previewEnabled) {
            PreviewFrameCard(bitmap = previewBitmap, isMonitoring = state is ScannerState.Monitoring)
        }

        // 5. Real-time Log Console
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "运行日志 (${logs.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = { controller.clearLogs() },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ClearAll,
                            contentDescription = "清空日志",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                val listState = rememberLazyListState()
                LaunchedEffect(logs.size) {
                    if (logs.isNotEmpty()) {
                        listState.animateScrollToItem(logs.lastIndex)
                    }
                }
                if (logs.isEmpty()) {
                    Text(
                        text = "等待启动监听…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 90.dp, max = 210.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        items(logs) { entry ->
                            val color = when (entry.level) {
                                LogLevel.SUCCESS -> Color(0xFF2E7D32)
                                LogLevel.WARN -> Color(0xFFEF6C00)
                                LogLevel.ERROR -> MaterialTheme.colorScheme.error
                                LogLevel.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = "[${entry.time}] ${entry.message}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = color
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBannerCard(
    state: ScannerState,
    stats: com.separ.mhyscanner.model.ScanStats,
    onDismiss: () -> Unit
) {
    val (container, title, subtitle) = when (state) {
        is ScannerState.Idle -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            "待机中",
            "纯硬件解码无缓冲直扫，支持崩坏3 / 原神 / 星铁 / 绝区零官服"
        )
        is ScannerState.Connecting -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            "连接中",
            state.message
        )
        is ScannerState.Monitoring -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            "正在监听 · ${state.platform.displayName} ${state.roomId}",
            "编码 ${stats.codec} | ${stats.resolution} | 解码 ${stats.decodedFps}fps | 扫码 ${stats.scannedFps}fps (${stats.lastScanMs}ms/帧)"
        )
        is ScannerState.PendingConfirm -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            "已锁定 ${state.pending.gameType.displayName} 二维码",
            "等待你确认使用 [${state.pending.account.nickname}] 登录"
        )
        is ScannerState.Success -> Triple(
            Color(0xFF1B5E20).copy(alpha = 0.16f),
            "抢码登录成功！(${state.gameType.displayName})",
            "账号 [${state.accountName}] 已确认登录，耗时 ${state.elapsedMs}ms"
        )
        is ScannerState.Error -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            "任务已停止",
            state.message
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            if (state is ScannerState.Success || state is ScannerState.Error) {
                OutlinedButton(onClick = onDismiss) {
                    Text("知道了", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun PreviewFrameCard(bitmap: Bitmap?, isMonitoring: Boolean) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "实时预览帧（灰度抽帧 · 仅调试核对画面用）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "直播流预览帧",
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f))
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isMonitoring) "等待首个解码帧..." else "启动监听后将在此显示画面",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
