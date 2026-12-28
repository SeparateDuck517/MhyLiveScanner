package com.separ.mhyscanner.service

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.model.Account
import com.separ.mhyscanner.model.GameType
import com.separ.mhyscanner.model.LivePlatform
import com.separ.mhyscanner.model.LogEntry
import com.separ.mhyscanner.model.LogLevel
import com.separ.mhyscanner.model.PendingLoginConfirm
import com.separ.mhyscanner.model.ScanStats
import com.separ.mhyscanner.model.ScannerState
import com.separ.mhyscanner.network.LiveStreamResolver
import com.separ.mhyscanner.network.MhyApiClient
import com.separ.mhyscanner.network.StreamResolveResult
import com.separ.mhyscanner.scanner.LiveStreamScannerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

class ScannerController(
    private val context: Context,
    private val accountStore: AccountStore,
    private val mhyApi: MhyApiClient,
    private val streamResolver: LiveStreamResolver,
    private val streamHttpClient: OkHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val qrLock = Mutex()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val logIdGen = AtomicLong(0L)

    private val _state = MutableStateFlow<ScannerState>(ScannerState.Idle)
    val state: StateFlow<ScannerState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(ScanStats())
    val stats: StateFlow<ScanStats> = _stats.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    @Volatile
    private var monitorJob: Job? = null

    @Volatile
    private var confirmJob: Job? = null

    @Volatile
    private var activeEngine: LiveStreamScannerEngine? = null

    @Volatile
    private var consumedTicket: String? = null

    @Volatile
    private var lastFailedTicket: String? = null

    @Volatile
    private var lastFailedAtMs: Long = 0L

    companion object {
        private const val FAILED_TICKET_COOLDOWN_MS = 1500L
        private const val MAX_RECONNECT_ATTEMPTS = 5
        private const val STABLE_RUN_RESET_MS = 30_000L
        private val RECONNECT_DELAYS_MS = longArrayOf(2_000L, 4_000L, 8_000L, 12_000L, 15_000L)
    }

    fun isRunning(): Boolean {
        return _state.value is ScannerState.Connecting || _state.value is ScannerState.Monitoring
    }

    fun appendLog(level: LogLevel, message: String) {
        when (level) {
            LogLevel.ERROR -> Log.e("MhyScanner", message)
            LogLevel.WARN -> Log.w("MhyScanner", message)
            else -> Log.i("MhyScanner", message)
        }
        val entry = LogEntry(logIdGen.incrementAndGet(), LocalTime.now().format(timeFmt), level, message)
        _logs.update { (it + entry).takeLast(120) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun startMonitoring(platform: LivePlatform, roomIdOrUrl: String) {
        if (isRunning() || _state.value is ScannerState.Confirming) {
            appendLog(LogLevel.WARN, "当前任务正在执行中，请先等待完成或停止")
            return
        }

        val account = accountStore.getSelectedAccount()
        if (account == null) {
            _state.value = ScannerState.Error("请先在「账号管理」中添加并选择一个米游社官服账号")
            appendLog(LogLevel.ERROR, "未选择任何账号")
            return
        }

        val trimmedRoom = roomIdOrUrl.trim()
        if (trimmedRoom.isBlank()) {
            _state.value = ScannerState.Error("请输入直播间 RID 或 FLV 链接")
            return
        }

        accountStore.updateSettings {
            it.copy(lastPlatform = platform, lastRoomId = trimmedRoom)
        }

        consumedTicket = null
        lastFailedTicket = null
        lastFailedAtMs = 0L
        _stats.value = ScanStats()
        _previewBitmap.value = null
        _state.value = ScannerState.Connecting("正在校验账号与解析直播流...")
        appendLog(LogLevel.INFO, "准备启动：账号 [${account.nickname}]，平台 [${platform.displayName}]，目标 [$trimmedRoom]")

        ScannerForegroundService.start(context, "正在连接 ${platform.displayName} $trimmedRoom...")

        monitorJob = scope.launch {
            try {
                // 1. Validate stoken & pre-warm miHoYo TLS in parallel
                launch { mhyApi.prewarmConnections() }
                val stokenValid = mhyApi.checkStokenValid(account)
                if (!stokenValid) {
                    failAndStop("账号 [${account.nickname}] 的 SToken 已失效，请重新添加或更新 Cookie")
                    return@launch
                }
                appendLog(LogLevel.INFO, "SToken 校验通过 (${account.nickname})")

                // 2. Resolve live stream URL & monitor with bounded exponential-backoff reconnect
                var reconnectAttempt = 0
                var hasEverConnected = false

                while (true) {
                    val settings = accountStore.settings.value
                    val resolved = streamResolver.resolve(
                        platform = platform,
                        roomIdOrUrl = trimmedRoom,
                        biliCookie = settings.biliCookie,
                        douyinCookie = settings.douyinCookie
                    )

                    val streamInfo = when (resolved) {
                        is StreamResolveResult.Success -> resolved
                        is StreamResolveResult.NotLive -> {
                            failAndStop(resolved.message)
                            if (hasEverConnected) {
                                ScannerForegroundService.notifyAlert(
                                    context,
                                    "直播已结束",
                                    "${platform.displayName} $trimmedRoom 当前已下播"
                                )
                            }
                            return@launch
                        }
                        is StreamResolveResult.Absent -> {
                            failAndStop(resolved.message)
                            return@launch
                        }
                        is StreamResolveResult.Error -> {
                            if (!hasEverConnected || reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
                                val suffix = if (hasEverConnected) "（已重试 $MAX_RECONNECT_ATTEMPTS 次）" else ""
                                failAndStop("${resolved.message}$suffix")
                                if (hasEverConnected) {
                                    ScannerForegroundService.notifyAlert(
                                        context,
                                        "直播流中断",
                                        "${platform.displayName} $trimmedRoom 重连失败"
                                    )
                                }
                                return@launch
                            }
                            val delayMs = RECONNECT_DELAYS_MS[reconnectAttempt.coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
                            reconnectAttempt++
                            val delaySec = delayMs / 1000L
                            val msg = "重连取流失败 (${resolved.message})，${delaySec}秒后重试 ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)..."
                            appendLog(LogLevel.WARN, msg)
                            _state.value = ScannerState.Connecting(msg)
                            ScannerForegroundService.updateStatus(context, msg)
                            delay(delayMs)
                            continue
                        }
                    }

                    appendLog(LogLevel.INFO, "取流成功: ${streamInfo.detail}")
                    _state.value = ScannerState.Monitoring(platform, trimmedRoom, account.nickname)
                    ScannerForegroundService.updateStatus(
                        context,
                        "监听中 · ${platform.displayName} $trimmedRoom (${account.nickname})"
                    )

                    val runStartMs = System.currentTimeMillis()
                    var streamFailure: Exception? = null
                    val engine = LiveStreamScannerEngine(
                        streamClient = streamHttpClient,
                        previewEnabledProvider = { accountStore.settings.value.previewEnabled },
                        tryHarderProvider = { accountStore.settings.value.tryHarder },
                        maxScanFpsProvider = { accountStore.settings.value.maxScanFps },
                        onStats = { st -> _stats.value = st },
                        onPreviewFrame = { bmp -> _previewBitmap.value = bmp },
                        onLog = { lvl, msg -> appendLog(lvl, msg) },
                        onQrDetected = { rawText -> handleDecodedQr(rawText, account) }
                    )
                    activeEngine = engine
                    try {
                        engine.run(this, streamInfo.streamUrl, streamInfo.headers)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        streamFailure = e
                    } finally {
                        activeEngine = null
                        _previewBitmap.value = null
                    }

                    val cur = _state.value
                    if (cur !is ScannerState.Monitoring) {
                        if (streamFailure != null &&
                            (cur is ScannerState.PendingConfirm || cur is ScannerState.Confirming || cur is ScannerState.Success || cur is ScannerState.Idle)
                        ) {
                            appendLog(LogLevel.INFO, "直播流已随任务结束关闭")
                        }
                        break
                    }

                    hasEverConnected = true
                    val runDurationMs = System.currentTimeMillis() - runStartMs
                    if (runDurationMs >= STABLE_RUN_RESET_MS) {
                        reconnectAttempt = 0
                    }

                    val reason = streamFailure?.let { it.message ?: it.javaClass.simpleName } ?: "流已关闭"
                    if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
                        val finalMsg = "直播中断 ($reason)，已达到最大重连次数 ($MAX_RECONNECT_ATTEMPTS)"
                        appendLog(LogLevel.WARN, finalMsg)
                        _state.value = ScannerState.Error(finalMsg)
                        ScannerForegroundService.notifyAlert(
                            context,
                            "直播流中断",
                            "${platform.displayName} $trimmedRoom 已停止推流或重连失败"
                        )
                        break
                    }

                    val delayMs = RECONNECT_DELAYS_MS[reconnectAttempt.coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
                    reconnectAttempt++
                    val delaySec = delayMs / 1000L
                    val retryMsg = "直播流断开 ($reason)，${delaySec}秒后自动重连 ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)..."
                    appendLog(LogLevel.WARN, retryMsg)
                    _state.value = ScannerState.Connecting(retryMsg)
                    ScannerForegroundService.updateStatus(context, retryMsg)
                    delay(delayMs)
                }
            } catch (_: CancellationException) {
                appendLog(LogLevel.INFO, "已停止监听")
                if (_state.value is ScannerState.Connecting || _state.value is ScannerState.Monitoring) {
                    _state.value = ScannerState.Idle
                }
            } catch (e: Exception) {
                val cur = _state.value
                if (cur is ScannerState.PendingConfirm || cur is ScannerState.Confirming || cur is ScannerState.Success || cur is ScannerState.Idle) {
                    appendLog(LogLevel.INFO, "直播流已随任务结束关闭")
                } else {
                    failAndStop("监听异常: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                activeEngine = null
                _previewBitmap.value = null
                ScannerForegroundService.stop(context)
            }
        }
    }

    private fun shouldSkipTicket(ticket: String): Boolean {
        if (ticket == consumedTicket) return true
        if (ticket == lastFailedTicket) {
            val elapsed = System.currentTimeMillis() - lastFailedAtMs
            if (elapsed < FAILED_TICKET_COOLDOWN_MS) return true
        }
        return false
    }

    private suspend fun handleDecodedQr(rawText: String, account: Account): Boolean {
        val parsed = MhyApiClient.parseGameQrCode(rawText) ?: return false
        if (shouldSkipTicket(parsed.ticket)) return false
        if (!qrLock.tryLock()) return false

        try {
            if (shouldSkipTicket(parsed.ticket)) return false
            val delayMs = accountStore.settings.value.scanDelayMs.coerceIn(0, 10_000)
            if (delayMs > 0) {
                appendLog(
                    LogLevel.SUCCESS,
                    "捕获 ${parsed.gameType.displayName} 二维码 (ticket=${parsed.ticket.take(8)}...)，按设定延迟 ${delayMs}ms 后发起扫码..."
                )
                delay(delayMs.toLong())
                if (!isRunning()) {
                    appendLog(LogLevel.WARN, "延迟等待期间已停止监听，取消本次扫码")
                    return true
                }
            } else {
                appendLog(LogLevel.SUCCESS, "捕获 ${parsed.gameType.displayName} 二维码 (ticket=${parsed.ticket.take(8)}...)")
            }

            val t0 = System.currentTimeMillis()
            val scanRes = mhyApi.pandaScanQrCode(parsed.gameType, parsed.ticket)
            if (scanRes.isFailure) {
                val errMsg = scanRes.exceptionOrNull()?.message.orEmpty()
                appendLog(LogLevel.ERROR, "抢码失败: $errMsg（${FAILED_TICKET_COOLDOWN_MS}ms 后允许重试）")
                lastFailedTicket = parsed.ticket
                lastFailedAtMs = System.currentTimeMillis()
                return false
            }

            val passportUrl = scanRes.getOrThrow()
            consumedTicket = parsed.ticket
            vibrateNotice()

            if (accountStore.settings.value.autoLogin) {
                appendLog(LogLevel.INFO, "自动确认登录中...")
                val ok = finishLogin(account, parsed.gameType, passportUrl, t0)
                if (!ok) {
                    _state.value = ScannerState.Error("二次确认登录失败，请检查账号状态")
                }
            } else {
                val pending = PendingLoginConfirm(
                    gameType = parsed.gameType,
                    account = account,
                    ticket = parsed.ticket,
                    passportUrl = passportUrl
                )
                _state.value = ScannerState.PendingConfirm(pending)
                appendLog(LogLevel.SUCCESS, "已锁定 ${parsed.gameType.displayName} 登录码，等待手动确认")
                ScannerForegroundService.notifyAlert(
                    context,
                    "已捕获 ${parsed.gameType.displayName} 登录码",
                    "请回到应用确认使用 [${account.nickname}] 登录"
                )
            }
            return true
        } finally {
            qrLock.unlock()
        }
    }

    fun confirmPendingLogin() {
        val current = _state.value as? ScannerState.PendingConfirm ?: return
        val pending = current.pending
        val nextState = ScannerState.Confirming("正在确认登录 ${pending.gameType.displayName}...")
        if (!_state.compareAndSet(current, nextState)) return
        confirmJob?.cancel()
        confirmJob = scope.launch {
            try {
                val t0 = System.currentTimeMillis()
                val ok = finishLogin(pending.account, pending.gameType, pending.passportUrl, t0)
                if (!ok) {
                    _state.value = ScannerState.Error("确认登录失败（二维码可能已过期）")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = "确认登录异常: ${e.message ?: e.javaClass.simpleName}"
                appendLog(LogLevel.ERROR, msg)
                _state.value = ScannerState.Error(msg)
            } finally {
                confirmJob = null
            }
        }
    }

    fun cancelPendingLogin() {
        val current = _state.value as? ScannerState.PendingConfirm ?: return
        if (_state.compareAndSet(current, ScannerState.Idle)) {
            appendLog(LogLevel.WARN, "已取消本次登录确认")
        }
    }

    private suspend fun finishLogin(
        account: Account,
        gameType: GameType,
        passportUrl: String,
        startMs: Long
    ): Boolean {
        val step1 = mhyApi.qrCodeScan(account, passportUrl)
        if (step1.isFailure) {
            appendLog(LogLevel.ERROR, "scanQRLogin 失败: ${step1.exceptionOrNull()?.message}")
            return false
        }
        val step2 = mhyApi.qrCodeConfirm(account, passportUrl)
        if (step2.isFailure) {
            appendLog(LogLevel.ERROR, "confirmQRLogin 失败: ${step2.exceptionOrNull()?.message}")
            return false
        }
        val elapsed = System.currentTimeMillis() - startMs
        appendLog(LogLevel.SUCCESS, "登录成功！[${gameType.displayName}] 账号 [${account.nickname}] (${elapsed}ms)")
        _state.value = ScannerState.Success(gameType, account.nickname, elapsed)
        vibrateNotice()
        ScannerForegroundService.notifyAlert(
            context,
            "抢码登录成功 (${gameType.displayName})",
            "已使用 [${account.nickname}] 确认登录，耗时 ${elapsed}ms"
        )
        return true
    }

    fun stopMonitoring() {
        activeEngine?.stop()
        monitorJob?.cancel()
        monitorJob = null
        _previewBitmap.value = null
        val cur = _state.value
        if (cur !is ScannerState.PendingConfirm && cur !is ScannerState.Confirming && cur !is ScannerState.Success) {
            _state.value = ScannerState.Idle
        }
        ScannerForegroundService.stop(context)
    }

    fun dismissResultState() {
        if (_state.value is ScannerState.Success || _state.value is ScannerState.Error) {
            _state.value = ScannerState.Idle
        }
    }

    private fun failAndStop(message: String) {
        appendLog(LogLevel.ERROR, message)
        _state.value = ScannerState.Error(message)
        ScannerForegroundService.stop(context)
    }

    private fun vibrateNotice() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(220, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
}
