package com.separ.mhyscanner.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.model.Account
import com.separ.mhyscanner.network.MhyApiClient
import com.separ.mhyscanner.network.QrLoginPollResult
import com.separ.mhyscanner.scanner.QrCodeScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AddAccountDialog(
    mhyApi: MhyApiClient,
    onAccountAdded: (Account) -> Unit,
    onDismiss: () -> Unit
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var cookieInput by remember { mutableStateOf("") }
    var cookieNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    // QR Login states
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrStatusText by remember { mutableStateOf("正在获取米游社登录二维码...") }
    var qrExpired by remember { mutableStateOf(false) }
    var qrRefreshTrigger by remember { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(tabIndex, qrRefreshTrigger) {
        if (tabIndex != 1) return@LaunchedEffect
        qrBitmap = null
        qrExpired = false
        qrStatusText = "正在获取米游社登录二维码..."
        errorMsg = null

        val sessionRes = mhyApi.createQrLogin()
        if (sessionRes.isFailure) {
            qrStatusText = sessionRes.exceptionOrNull()?.message ?: "获取二维码失败"
            qrExpired = true
            return@LaunchedEffect
        }
        val session = sessionRes.getOrThrow()
        qrBitmap = withContext(Dispatchers.Default) {
            QrCodeScanner.generateQrBitmap(session.url, 480)
        }
        qrStatusText = "请使用另一台设备的米游社 App 扫码，或截图后用本机米游社识别"

        var transientFailCount = 0
        while (isActive && tabIndex == 1) {
            delay(1500L)
            when (val poll = mhyApi.queryQrLoginStatus(session.ticket)) {
                QrLoginPollResult.Created -> {
                    transientFailCount = 0
                }
                QrLoginPollResult.Scanned -> {
                    transientFailCount = 0
                    qrStatusText = "已扫码，请在米游社 App 上点击确认登录..."
                }
                is QrLoginPollResult.Confirmed -> {
                    qrStatusText = "登录成功，正在拉取昵称..."
                    val nickname = mhyApi.getMysNickname(poll.uid)
                    onAccountAdded(
                        Account(
                            uid = poll.uid,
                            mid = poll.mid,
                            stoken = poll.stoken,
                            nickname = nickname
                        )
                    )
                    return@LaunchedEffect
                }
                is QrLoginPollResult.TransientError -> {
                    transientFailCount++
                    if (transientFailCount >= 3) {
                        qrStatusText = "网络异常 (${poll.message})，请点击下方刷新重试"
                        qrExpired = true
                        return@LaunchedEffect
                    } else {
                        qrStatusText = "网络抖动，正在重试 ($transientFailCount/3)..."
                    }
                }
                QrLoginPollResult.Expired -> {
                    qrStatusText = "二维码已过期，点击下方刷新"
                    qrExpired = true
                    return@LaunchedEffect
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("添加官服账号") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                TabRow(selectedTabIndex = tabIndex) {
                    Tab(
                        selected = tabIndex == 0,
                        onClick = { tabIndex = 0; errorMsg = null },
                        text = { Text("粘贴 Cookie") }
                    )
                    Tab(
                        selected = tabIndex == 1,
                        onClick = { tabIndex = 1; errorMsg = null },
                        text = { Text("米游社扫码") }
                    )
                }

                Spacer(Modifier.height(12.dp))

                if (tabIndex == 0) {
                    OutlinedTextField(
                        value = cookieInput,
                        onValueChange = { cookieInput = it; errorMsg = null },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 5,
                        label = { Text("包含 stoken、mid、stuid 的 Cookie") },
                        placeholder = { Text("stoken=v2_xxx; stuid=123456; mid=xxx") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cookieNote,
                        onValueChange = { cookieNote = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("备注（可选）") }
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(210.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = qrBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "米游社登录二维码",
                                    modifier = Modifier.size(194.dp)
                                )
                            } else if (!qrExpired) {
                                CircularProgressIndicator()
                            }
                        }
                        Text(
                            text = qrStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (qrExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (qrExpired) {
                            OutlinedButton(onClick = { qrRefreshTrigger++ }) {
                                Text("刷新二维码")
                            }
                        }
                    }
                }

                errorMsg?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (tabIndex == 0) {
                Button(
                    enabled = !busy && cookieInput.isNotBlank(),
                    onClick = {
                        val parsed = AccountStore.parseMhyCookie(cookieInput)
                        if (parsed == null) {
                            errorMsg = "Cookie 格式不完整，必须包含 stoken、mid 和 stuid(或 ltuid/account_id)"
                            return@Button
                        }
                        busy = true
                        errorMsg = null
                        scope.launch {
                            val candidate = Account(
                                uid = parsed.uid,
                                mid = parsed.mid,
                                stoken = parsed.stoken,
                                nickname = "UID_${parsed.uid}",
                                note = cookieNote.trim()
                            )
                            val valid = mhyApi.checkStokenValid(candidate)
                            if (!valid) {
                                busy = false
                                errorMsg = "SToken 校验失败（已过期或无效）"
                                return@launch
                            }
                            val nickname = mhyApi.getMysNickname(parsed.uid)
                            busy = false
                            onAccountAdded(candidate.copy(nickname = nickname))
                        }
                    }
                ) {
                    Text(if (busy) "校验中..." else "校验并保存")
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}
