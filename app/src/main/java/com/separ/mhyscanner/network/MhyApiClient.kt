package com.separ.mhyscanner.network

import com.separ.mhyscanner.model.Account
import com.separ.mhyscanner.model.GameType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder

sealed interface QrLoginPollResult {
    data object Created : QrLoginPollResult
    data object Scanned : QrLoginPollResult
    data class Confirmed(val uid: String, val mid: String, val stoken: String) : QrLoginPollResult
    data object Expired : QrLoginPollResult
    data class TransientError(val message: String) : QrLoginPollResult
}

data class LoginQrSession(
    val ticket: String,
    val url: String
)

data class ParsedGameQr(
    val gameType: GameType,
    val ticket: String
)

class MhyApiClient(
    private val httpClient: OkHttpClient,
    private val deviceIdProvider: () -> String
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    companion object {
        private const val APP_ID_PASSPORT = "bll8iq97cem8"
        private const val APP_ID_QR_LOGIN = "dw9y09jqjpxc"

        private const val URL_CHECK_STOKEN = "https://api-takumi.mihoyo.com/auth/api/getActionTicketBySToken?action_type=game_role"
        private const val URL_CREATE_QR_LOGIN = "https://passport-api.mihoyo.com/account/ma-cn-passport/app/createQRLogin"
        private const val URL_QUERY_QR_STATUS = "https://passport-api.mihoyo.com/account/ma-cn-passport/app/queryQRLoginStatus"
        private const val URL_SCAN_QR_LOGIN = "https://passport-api.mihoyo.com/account/ma-cn-passport/app/scanQRLogin"
        private const val URL_CONFIRM_QR_LOGIN = "https://passport-api.mihoyo.com/account/ma-cn-passport/app/confirmQRLogin"
        private const val URL_MYS_USER_INFO = "https://bbs-api.miyoushe.com/user/api/getUserFullInfo"

        private fun parseQueryMap(urlStr: String): Map<String, String> {
            val rawQuery = runCatching { URI(urlStr).rawQuery }.getOrNull() ?: return emptyMap()
            val result = mutableMapOf<String, String>()
            rawQuery.split('&').forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                    val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                    if (key.isNotEmpty()) result[key] = value
                }
            }
            return result
        }

        fun parseGameQrCode(qrText: String): ParsedGameQr? {
            if (qrText.length < 40) return null

            // 1. Structured URL query parsing (resilient against param reordering)
            try {
                val query = parseQueryMap(qrText)
                val ticket = query["ticket"]
                if (!ticket.isNullOrBlank()) {
                    val byBiz = query["biz_key"]?.let { GameType.fromBizKey(it) }
                    val byAppId = query["app_id"]?.toIntOrNull()?.let { GameType.fromAppId(it) }
                    val game = byBiz ?: byAppId
                    if (game != null) {
                        return ParsedGameQr(gameType = game, ticket = ticket)
                    }
                }
            } catch (_: Exception) {
            }

            // 2. Fallback to original MHY_Scanner offset-79 + last-24-chars rule
            if (qrText.length >= 85) {
                val sig = qrText.substring(79, 82)
                val game = GameType.fromLegacySignature(sig)
                if (game != null) {
                    val ticket = qrText.substring(qrText.length - 24)
                    return ParsedGameQr(gameType = game, ticket = ticket)
                }
            }

            return null
        }

        internal fun extractPassportParams(passportUrl: String): Pair<String, List<String>> {
            val query = parseQueryMap(passportUrl)
            var tk = query["tk"].orEmpty()
            var rawTokenTypes = query["token_types"].orEmpty()

            if (tk.isBlank()) {
                val tkPos = passportUrl.indexOf("tk=")
                if (tkPos >= 0) {
                    val start = tkPos + 3
                    val end = listOf(passportUrl.indexOf('&', start), passportUrl.indexOf('#', start))
                        .filter { it >= 0 }.minOrNull() ?: passportUrl.length
                    tk = runCatching { URLDecoder.decode(passportUrl.substring(start, end), "UTF-8") }
                        .getOrDefault(passportUrl.substring(start, end))
                }
            }

            if (rawTokenTypes.isBlank()) {
                val ttPos = passportUrl.indexOf("token_types=")
                if (ttPos >= 0) {
                    val start = ttPos + 12
                    val end = listOf(passportUrl.indexOf('#', start), passportUrl.indexOf('&', start))
                        .filter { it >= 0 }.minOrNull() ?: passportUrl.length
                    rawTokenTypes = runCatching { URLDecoder.decode(passportUrl.substring(start, end), "UTF-8") }
                        .getOrDefault(passportUrl.substring(start, end))
                }
            }

            if (tk.isBlank()) {
                error("无法从 passport_qr_url 提取 tk")
            }
            val tokenTypeList = rawTokenTypes.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return tk to tokenTypeList
        }
    }

    suspend fun prewarmConnections() = withContext(Dispatchers.IO) {
        listOf(
            "https://api-sdk.mihoyo.com/",
            "https://passport-api.mihoyo.com/"
        ).forEach { url ->
            runCatching {
                val req = Request.Builder().url(url).head().build()
                httpClient.newCall(req).execute().close()
            }
        }
    }

    suspend fun checkStokenValid(account: Account): Boolean = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(URL_CHECK_STOKEN)
            .header("Cookie", "stuid=${account.uid};stoken=${account.stoken};mid=${account.mid}")
            .get()
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val body = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(body).jsonObject
                obj["retcode"]?.jsonPrimitive?.intOrNull == 0
            }
        }.getOrDefault(false)
    }

    suspend fun getMysNickname(uid: String): String = withContext(Dispatchers.IO) {
        val url = URL_MYS_USER_INFO.toHttpUrl().newBuilder()
            .addQueryParameter("uid", uid)
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use "UID_$uid"
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                obj["data"]?.jsonObject
                    ?.get("user_info")?.jsonObject
                    ?.get("nickname")?.jsonPrimitive?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: "UID_$uid"
            }
        }.getOrDefault("UID_$uid")
    }

    suspend fun createQrLogin(): Result<LoginQrSession> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(URL_CREATE_QR_LOGIN)
                .header("x-rpc-app_id", APP_ID_QR_LOGIN)
                .header("x-rpc-device_id", deviceIdProvider())
                .post("{}".toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("获取登录二维码失败 (HTTP ${resp.code})")
                val text = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(text).jsonObject
                val retcode = obj["retcode"]?.jsonPrimitive?.intOrNull ?: -1
                if (retcode != 0) {
                    val msg = obj["message"]?.jsonPrimitive?.content ?: "retcode=$retcode"
                    error("获取登录二维码失败: $msg")
                }
                val data = obj["data"]?.jsonObject ?: error("登录二维码响应缺少 data")
                val ticket = data["ticket"]?.jsonPrimitive?.content.orEmpty()
                val url = data["url"]?.jsonPrimitive?.content.orEmpty()
                if (ticket.isBlank() || url.isBlank()) error("登录二维码字段不完整")
                LoginQrSession(ticket = ticket, url = url)
            }
        }
    }

    suspend fun queryQrLoginStatus(ticket: String): QrLoginPollResult = withContext(Dispatchers.IO) {
        try {
            val payload = buildJsonObject { put("ticket", ticket) }.toString()
            val req = Request.Builder()
                .url(URL_QUERY_QR_STATUS)
                .header("x-rpc-app_id", APP_ID_QR_LOGIN)
                .header("x-rpc-device_id", deviceIdProvider())
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use QrLoginPollResult.TransientError("HTTP ${resp.code}")
                }
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val retcode = obj["retcode"]?.jsonPrimitive?.intOrNull ?: -1
                if (retcode != 0) {
                    return@use QrLoginPollResult.Expired
                }
                val data = obj["data"]?.jsonObject ?: return@use QrLoginPollResult.Expired
                when (data["status"]?.jsonPrimitive?.content) {
                    "Created" -> QrLoginPollResult.Created
                    "Scanned" -> QrLoginPollResult.Scanned
                    "Confirmed" -> {
                        val stoken = data["tokens"]?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("token")?.jsonPrimitive?.content.orEmpty()
                        val userInfo = data["user_info"]?.jsonObject
                        val uid = userInfo?.get("aid")?.jsonPrimitive?.content.orEmpty()
                        val mid = userInfo?.get("mid")?.jsonPrimitive?.content.orEmpty()
                        if (stoken.isBlank() || uid.isBlank() || mid.isBlank()) {
                            QrLoginPollResult.TransientError("确认响应字段缺失")
                        } else {
                            QrLoginPollResult.Confirmed(uid = uid, mid = mid, stoken = stoken)
                        }
                    }
                    else -> QrLoginPollResult.Expired
                }
            }
        } catch (e: Exception) {
            QrLoginPollResult.TransientError(e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun pandaScanQrCode(gameType: GameType, ticket: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val deviceId = deviceIdProvider()
            val payload = buildJsonObject {
                put("passport_app_id", APP_ID_PASSPORT)
                put("ticket", ticket)
                put("app_id", gameType.appId)
                put("device", deviceId)
                put("ts", System.currentTimeMillis() / 1000L)
            }.toString()

            val req = Request.Builder()
                .url(gameType.scanUrl)
                .header("x-rpc-app_id", APP_ID_PASSPORT)
                .header("x-rpc-device_id", deviceId)
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("PandaScan HTTP ${resp.code}")
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val retcode = obj["retcode"]?.jsonPrimitive?.intOrNull ?: -1
                if (retcode != 0) {
                    val msg = obj["message"]?.jsonPrimitive?.content ?: "retcode=$retcode"
                    error("PandaScan 失败 ($retcode): $msg")
                }
                val passportUrl = obj["data"]?.jsonObject
                    ?.get("passport_qr_url")?.jsonPrimitive?.content
                    .orEmpty()
                if (passportUrl.isBlank()) {
                    error("未返回 passport_qr_url")
                }
                passportUrl
            }
        }
    }

    suspend fun qrCodeScan(account: Account, passportUrl: String): Result<Unit> =
        performQrLoginAction(URL_SCAN_QR_LOGIN, account, passportUrl)

    suspend fun qrCodeConfirm(account: Account, passportUrl: String): Result<Unit> =
        performQrLoginAction(URL_CONFIRM_QR_LOGIN, account, passportUrl)

    private suspend fun performQrLoginAction(
        url: String,
        account: Account,
        passportUrl: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (tk, tokenTypes) = extractPassportParams(passportUrl)
            val payload = buildJsonObject {
                put("ticket", tk)
                put(
                    "token_types",
                    buildJsonArray {
                        if (tokenTypes.isEmpty()) {
                            add(JsonPrimitive(""))
                        } else {
                            tokenTypes.forEach { add(JsonPrimitive(it)) }
                        }
                    }
                )
            }.toString()

            val req = Request.Builder()
                .url(url)
                .header("x-rpc-app_id", APP_ID_PASSPORT)
                .header("x-rpc-device_id", deviceIdProvider())
                .header("Cookie", "stoken=${account.stoken};mid=${account.mid}")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("确认接口 HTTP ${resp.code}")
                val obj: JsonObject = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val retcode = obj["retcode"]?.jsonPrimitive?.intOrNull ?: -1
                if (retcode != 0) {
                    val msg = obj["message"]?.jsonPrimitive?.content ?: "retcode=$retcode"
                    error("确认接口失败 ($retcode): $msg")
                }
            }
        }
    }
}
