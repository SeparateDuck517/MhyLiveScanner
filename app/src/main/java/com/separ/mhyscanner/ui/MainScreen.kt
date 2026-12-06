package com.separ.mhyscanner.ui

import android.graphics.Bitmap
import android.widget.Toast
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.model.FavoriteRoom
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
    val context = LocalContext.current
    val accounts by accountStore.accounts.collectAsState()
    val settings by accountStore.settings.collectAsState()
    val favoriteRooms by accountStore.favoriteRooms.collectAsState()
    val state by controller.state.collectAsState()
    val stats by controller.stats.collectAsState()
    val previewBitmap by controller.previewBitmap.collectAsState()
    val logs by controller.logs.collectAsState()

    var selectedPlatform by remember(settings.lastPlatform) { mutableStateOf(settings.lastPlatform) }
    var roomInput by remember(settings.lastRoomId) { mutableStateOf(settings.lastRoomId) }
    var accountMenuExpanded by remember { mutableStateOf(false) }

    var favoriteEditorTarget by remember { mutableStateOf<FavoriteRoom?>(null) }
    var showManageFavoritesDialog by remember { mutableStateOf(false) }
    var showDelayDialog by remember { mutableStateOf(false) }

    val currentFav = remember(favoriteRooms, selectedPlatform, roomInput) {
        val trimmed = roomInput.trim()
        if (trimmed.isEmpty()) null
        else favoriteRooms.firstOrNull { it.platform == selectedPlatform && it.roomId == trimmed }
    }

    val selectedAccount = remember(accounts, settings.selectedAccountUid) {
        accounts.firstOrNull { it.uid == settings.selectedAccountUid } ?: accounts.firstOrNull()
    }
    val isRunning = state is ScannerState.Connecting || state is ScannerState.Monitoring

    // Add / edit favorite room dialog
    favoriteEditorTarget?.let { target ->
        val alreadyExists = favoriteRooms.any { it.id == target.id }
        var remark by remember(target.id, target.name) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { favoriteEditorTarget = null },
            title = { Text(if (alreadyExists) "编辑收藏直播间" else "收藏直播间") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${target.platform.displayName} · ${target.roomId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = remark,
                        onValueChange = { remark = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("主播/直播间备注名（可选）") },
                        placeholder = { Text("留空则直接显示 RID") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    accountStore.upsertFavoriteRoom(target.platform, target.roomId, remark)
                    favoriteEditorTarget = null
                    Toast.makeText(context, "已保存收藏直播间", Toast.LENGTH_SHORT).show()
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (alreadyExists) {
                        TextButton(onClick = {
                            accountStore.deleteFavoriteRoom(target.id)
                            favoriteEditorTarget = null
                            Toast.makeText(context, "已移除收藏", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("移除收藏", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = { favoriteEditorTarget = null }) {
                        Text("取消")
                    }
                }
            }
        )
    }

    // Manage favorite rooms dialog
    if (showManageFavoritesDialog) {
        AlertDialog(
            onDismissRequest = { showManageFavoritesDialog = false },
            title = { Text("管理收藏直播间 (${favoriteRooms.size})") },
            text = {
                if (favoriteRooms.isEmpty()) {
                    Text("暂无收藏直播间", style = MaterialTheme.typography.bodyMedium)
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(favoriteRooms, key = { it.id }) { fav ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (!isRunning) {
                                            selectedPlatform = fav.platform
                                            roomInput = fav.roomId
                                            showManageFavoritesDialog = false
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fav.name.ifBlank { fav.roomId },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${fav.platform.shortLabel} · ${fav.roomId}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        showManageFavoritesDialog = false
                                        favoriteEditorTarget = fav
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "编辑备注", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { accountStore.deleteFavoriteRoom(fav.id) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除收藏",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManageFavoritesDialog = false }) {
                    Text("完成")
                }
            }
        )
    }

    // Scan delay quick-config dialog
    if (showDelayDialog) {
        var delayText by remember(settings.scanDelayMs) { mutableStateOf(settings.scanDelayMs.toString()) }
        val presets = listOf(0, 200, 500, 1000, 2000)
        AlertDialog(
            onDismissRequest = { showDelayDialog = false },
            title = { Text("设置扫码延迟") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "捕获游戏二维码后等待指定毫秒再发起扫码请求（范围 0–10000 ms，0 表示零延迟立即抢码）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = delayText,
                        onValueChange = { input ->
                            delayText = input.filter { it.isDigit() }.take(5)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("延迟时间 (ms)") },
                        suffix = { Text("ms") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(presets) { preset ->
                            FilterChip(
                                selected = delayText.toIntOrNull() == preset,
                                onClick = { delayText = preset.toString() },
                                label = { Text(if (preset == 0) "0ms" else "${preset}ms", fontSize = 12.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val value = (delayText.toIntOrNull() ?: 0).coerceIn(0, 10_000)
                    accountStore.updateSettings { it.copy(scanDelayMs = value) }
                    showDelayDialog = false
                }) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDelayDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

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
                    ),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val trimmed = roomInput.trim()
                                if (trimmed.isNotEmpty()) {
                                    favoriteEditorTarget = currentFav ?: FavoriteRoom(
                                        id = "${selectedPlatform.name}:$trimmed",
                                        platform = selectedPlatform,
                                        roomId = trimmed,
                                        name = ""
                                    )
                                }
                            },
                            enabled = roomInput.isNotBlank()
                        ) {
                            Icon(
                                imageVector = if (currentFav != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = if (currentFav != null) "编辑收藏" else "收藏直播间",
                                tint = if (currentFav != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                )

                // Saved favorite rooms bar
                if (favoriteRooms.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "收藏直播间 (${favoriteRooms.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "管理",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable { showManageFavoritesDialog = true }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(favoriteRooms, key = { it.id }) { fav ->
                                val isCurrent = selectedPlatform == fav.platform && roomInput.trim() == fav.roomId
                                FilterChip(
                                    selected = isCurrent,
                                    enabled = !isRunning,
                                    onClick = {
                                        if (!isRunning) {
                                            selectedPlatform = fav.platform
                                            roomInput = fav.roomId
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "[${fav.platform.shortLabel}] ${fav.name.ifBlank { fav.roomId }}",
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                // Quick Toggles: Auto-login, Scan Delay & Optional Preview Frame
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDelayDialog = true },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text("扫码延迟", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "捕获二维码后等待再发扫码请求，监听中实时生效",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedButton(onClick = { showDelayDialog = true }) {
                        Text(
                            text = if (settings.scanDelayMs == 0) "0 ms" else "${settings.scanDelayMs} ms",
                            fontSize = 12.sp
                        )
                    }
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
