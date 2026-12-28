package com.separ.mhyscanner.model

import kotlinx.serialization.Serializable

enum class GameType(
    val appId: Int,
    val bizKey: String,
    val displayName: String,
    val scanUrl: String,
    val legacySignature: String
) {
    HONKAI3(
        appId = 1,
        bizKey = "bh3_cn",
        displayName = "崩坏3",
        scanUrl = "https://api-sdk.mihoyo.com/bh3_cn/combo/panda/qrcode/scan",
        legacySignature = "8F3"
    ),
    GENSHIN(
        appId = 4,
        bizKey = "hk4e_cn",
        displayName = "原神",
        scanUrl = "https://api-sdk.mihoyo.com/hk4e_cn/combo/panda/qrcode/scan",
        legacySignature = "9E&"
    ),
    STAR_RAIL(
        appId = 8,
        bizKey = "hkrpg_cn",
        displayName = "崩坏：星穹铁道",
        scanUrl = "https://api-sdk.mihoyo.com/hkrpg_cn/combo/panda/qrcode/scan",
        legacySignature = "8F%"
    ),
    ZZZ(
        appId = 12,
        bizKey = "nap_cn",
        displayName = "绝区零",
        scanUrl = "https://api-sdk.mihoyo.com/nap_cn/combo/panda/qrcode/scan",
        legacySignature = "%BA"
    );

    companion object {
        fun fromAppId(id: Int): GameType? = entries.firstOrNull { it.appId == id }
        fun fromBizKey(biz: String): GameType? = entries.firstOrNull { it.bizKey.equals(biz, ignoreCase = true) }
        fun fromLegacySignature(sig: String): GameType? = entries.firstOrNull { it.legacySignature == sig }
    }
}

@Serializable
enum class LivePlatform(val displayName: String, val shortLabel: String) {
    BILIBILI("B 站直播", "B站"),
    DOUYIN("抖音直播", "抖音"),
    DIRECT_FLV("FLV 直链", "FLV")
}

@Serializable
data class FavoriteRoom(
    val id: String,
    val platform: LivePlatform,
    val roomId: String,
    val name: String = ""
)

@Serializable
data class Account(
    val uid: String,
    val mid: String,
    val stoken: String,
    val nickname: String,
    val note: String = ""
) {
    fun toCookieString(): String = "stoken=$stoken; stuid=$uid; mid=$mid"
}

@Serializable
data class AppSettings(
    val autoLogin: Boolean = false,
    val previewEnabled: Boolean = false,
    val tryHarder: Boolean = false,
    val maxScanFps: Int = 10,
    val scanDelayMs: Int = 0,
    val biliCookie: String = "",
    val douyinCookie: String = "",
    val lastPlatform: LivePlatform = LivePlatform.BILIBILI,
    val lastRoomId: String = "",
    val selectedAccountUid: String? = null,
    val deviceId: String = ""
)

@Serializable
data class PersistedConfig(
    val accounts: List<Account> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val favoriteRooms: List<FavoriteRoom> = emptyList()
)

data class PendingLoginConfirm(
    val gameType: GameType,
    val account: Account,
    val ticket: String,
    val passportUrl: String
)

sealed interface ScannerState {
    data object Idle : ScannerState
    data class Connecting(val message: String) : ScannerState
    data class Monitoring(val platform: LivePlatform, val roomId: String, val accountName: String) : ScannerState
    data class PendingConfirm(val pending: PendingLoginConfirm) : ScannerState
    data class Confirming(val message: String) : ScannerState
    data class Success(val gameType: GameType, val accountName: String, val elapsedMs: Long) : ScannerState
    data class Error(val message: String) : ScannerState
}

data class ScanStats(
    val resolution: String = "-",
    val codec: String = "-",
    val decodedFps: Int = 0,
    val scannedFps: Int = 0,
    val totalScanned: Long = 0,
    val lastScanMs: Long = 0
)

enum class LogLevel { INFO, WARN, ERROR, SUCCESS }

data class LogEntry(
    val id: Long,
    val time: String,
    val level: LogLevel,
    val message: String
)
