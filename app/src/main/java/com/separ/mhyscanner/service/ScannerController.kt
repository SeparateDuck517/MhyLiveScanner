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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScannerController(
    private val context: Context,
    private val accountStore: AccountStore,
    private val mhyApi: MhyApiClient,
    private val streamResolver: LiveStreamResolver,
    private val streamHttpClient: OkHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val qrLock = Mutex()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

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
    private var activeEngine: LiveStreamScannerEngine? = null

    @Volatile
    private var lastTicket: String? = null

    fun isRunning(): Boolean {
        return _state.value is ScannerState.Connecting || _state.value is ScannerState.Monitoring
    }

    fun appendLog(level: LogLevel, message: String) {
        when (level) {
            LogLevel.ERROR -> Log.e("MhyScanner", message)
            LogLevel.WARN -> Log.w("MhyScanner", message)
            else -> Log.i("MhyScanner", message)
        }
        val entry = LogEntry(timeFmt.format(Date()), level, message)
        val cur = _logs.value
        _logs.value = (cur + entry).takeLast(120)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun startMonitoring(platform: LivePlatform, roomIdOrUrl: String) {
        if (isRunning()) {
            appendLog(LogLevel.WARN, "已在监听中，请先停止当前任务")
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

        lastTicket = null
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

                // 2. Resolve live stream URL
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
                        return@launch
                    }
                    is StreamResolveResult.Absent -> {
                        failAndStop(resolved.message)
                        return@launch
                    }
                    is StreamResolveResult.Error -> {
                        failAndStop(resolved.message)
                        return@launch
                    }
                }

                appendLog(LogLevel.INFO, "取流成功: ${streamInfo.detail}")
                _state.value = ScannerState.Monitoring(platform, trimmedRoom, account.nickname)
                ScannerForegroundService.updateStatus(
                    context,
                    "监听中 · ${platform.displayName} $trimmedRoom (${account.nickname})"
                )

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
                engine.run(this, streamInfo.streamUrl, streamInfo.headers)

                // If stream ended naturally while still in Monitoring state
                if (_state.value is ScannerState.Monitoring) {
                    appendLog(LogLevel.WARN, "直播流已断开")
                    _state.value = ScannerState.Error("直播中断或流已关闭")
                    ScannerForegroundService.notifyAlert(context, "直播流中断", "${platform.displayName} $trimmedRoom 已停止推流")
                }
            } catch (_: CancellationException) {
                appendLog(LogLevel.INFO, "已停止监听")
                if (_state.value is ScannerState.Connecting || _state.value is ScannerState.Monitoring) {
                    _state.value = ScannerState.Idle
                }
            } catch (e: Exception) {
                val cur = _state.value
                if (cur is ScannerState.PendingConfirm || cur is ScannerState.Success || cur is ScannerState.Idle) {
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

    private suspend fun handleDecodedQr(rawText: String, account: Account): Boolean {
        val parsed = MhyApiClient.parseGameQrCode(rawText) ?: return false
        if (parsed.ticket == lastTicket) return false
        if (!qrLock.tryLock()) return false

        try {
            if (parsed.ticket == lastTicket) return false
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
                appendLog(LogLevel.ERROR, "抢码失败: ${scanRes.exceptionOrNull()?.message}")
                lastTicket = parsed.ticket
                return false
            }

            val passportUrl = scanRes.getOrThrow()
            lastTicket = parsed.ticket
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
        scope.launch {
            val t0 = System.currentTimeMillis()
            _state.value = ScannerState.Connecting("正在确认登录 ${pending.gameType.displayName}...")
            val ok = finishLogin(pending.account, pending.gameType, pending.passportUrl, t0)
            if (!ok) {
                _state.value = ScannerState.Error("确认登录失败（二维码可能已过期）")
            }
        }
    }

    fun cancelPendingLogin() {
        if (_state.value is ScannerState.PendingConfirm) {
            appendLog(LogLevel.WARN, "已取消本次登录确认")
            _state.value = ScannerState.Idle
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
        if (_state.value !is ScannerState.PendingConfirm && _state.value !is ScannerState.Success) {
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
