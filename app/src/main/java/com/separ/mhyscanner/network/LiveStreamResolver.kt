package com.separ.mhyscanner.network

import com.separ.mhyscanner.model.LivePlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface StreamResolveResult {
    data class Success(
        val streamUrl: String,
        val headers: Map<String, String>,
        val detail: String
    ) : StreamResolveResult

    data class NotLive(val message: String) : StreamResolveResult
    data class Absent(val message: String) : StreamResolveResult
    data class Error(val message: String) : StreamResolveResult
}

class LiveStreamResolver(private val httpClient: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun sanitizeHeaderValue(raw: String): String {
            return raw.replace("\r", "")
                .replace("\n", "")
                .filter { ch -> ch == '\t' || (ch.code in 0x20..0x7E) }
                .trim()
        }

        internal fun extractRoomDigits(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.all { it.isDigit() } && trimmed.isNotEmpty()) return trimmed
            val match = Regex("""(?:live\.bilibili\.com/|live\.douyin\.com/|/|^)(\d{2,20})(?:[/?#]|$)""")
                .find(trimmed)
            return match?.groupValues?.getOrNull(1)
        }
    }

    suspend fun resolve(
        platform: LivePlatform,
        roomIdOrUrl: String,
        biliCookie: String = "",
        douyinCookie: String = ""
    ): StreamResolveResult = withContext(Dispatchers.IO) {
        val input = roomIdOrUrl.trim()
        if (input.isBlank()) {
            return@withContext StreamResolveResult.Error("请输入直播间 RID 或 FLV 链接")
        }
        when (platform) {
            LivePlatform.BILIBILI -> {
                val rid = extractRoomDigits(input)
                    ?: return@withContext StreamResolveResult.Error("无效的 B 站直播间 RID（请输入纯数字或直播间链接）")
                resolveBilibili(rid, sanitizeHeaderValue(biliCookie))
            }
            LivePlatform.DOUYIN -> {
                val rid = extractRoomDigits(input)
                    ?: return@withContext StreamResolveResult.Error("无效的抖音直播间 RID（请输入网址末尾纯数字或直播间链接）")
                resolveDouyin(rid, sanitizeHeaderValue(douyinCookie))
            }
            LivePlatform.DIRECT_FLV -> {
                val parsedUrl = input.toHttpUrlOrNull()
                if (parsedUrl == null || (parsedUrl.scheme != "http" && parsedUrl.scheme != "https")) {
                    StreamResolveResult.Error("FLV 直链格式无效，请输入合法的 http:// 或 https:// 链接（不含空格）")
                } else {
                    StreamResolveResult.Success(
                        streamUrl = parsedUrl.toString(),
                        headers = mapOf("User-Agent" to DESKTOP_UA),
                        detail = "自定义 FLV 直链"
                    )
                }
            }
        }
    }

    private fun resolveBilibili(roomId: String, customCookie: String): StreamResolveResult {
        return try {
            val initUrl = "https://api.live.bilibili.com/room/v1/Room/room_init"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("id", roomId)
                .build()
            val initReqBuilder = Request.Builder()
                .url(initUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://live.bilibili.com/")
            if (customCookie.isNotEmpty()) {
                initReqBuilder.header("Cookie", customCookie)
            }

            val realRoomId = httpClient.newCall(initReqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return StreamResolveResult.Error("B 站房间初始化 HTTP ${resp.code}")
                }
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
                if (code == 60004) return StreamResolveResult.Absent("B 站直播间 $roomId 不存在")
                if (code != 0) {
                    val msg = root["message"]?.jsonPrimitive?.content ?: "code=$code"
                    return StreamResolveResult.Error("B 站房间查询失败: $msg")
                }
                val data = root["data"]?.jsonObject
                    ?: return StreamResolveResult.Error("B 站房间响应缺少 data")
                val liveStatus = data["live_status"]?.jsonPrimitive?.intOrNull ?: 0
                if (liveStatus != 1) return StreamResolveResult.NotLive("B 站直播间 $roomId 当前未开播")
                data["room_id"]?.jsonPrimitive?.content ?: roomId
            }

            val playUrl = "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("room_id", realRoomId)
                .addQueryParameter("protocol", "0,1")
                .addQueryParameter("format", "0,2")
                .addQueryParameter("codec", "0,1")
                .addQueryParameter("qn", "10000")
                .addQueryParameter("only_audio", "0")
                .addQueryParameter("only_video", "0")
                .build()

            val playReqBuilder = Request.Builder()
                .url(playUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://live.bilibili.com/$realRoomId")
            if (customCookie.isNotEmpty()) {
                playReqBuilder.header("Cookie", customCookie)
            }

            httpClient.newCall(playReqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return StreamResolveResult.Error("B 站拉流接口 HTTP ${resp.code}")
                }
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
                if (code != 0) {
                    val msg = root["message"]?.jsonPrimitive?.content ?: "code=$code"
                    return StreamResolveResult.Error("B 站取流失败: $msg")
                }
                val streams = root["data"]?.jsonObject
                    ?.get("playurl_info")?.jsonObject
                    ?.get("playurl")?.jsonObject
                    ?.get("stream")?.jsonArray
                    ?: return StreamResolveResult.Error("B 站未返回可用流信息")

                val flvCandidate = pickBestBiliFlv(streams)
                    ?: return StreamResolveResult.Error("未找到可用的 B 站 HTTP-FLV 流（可尝试在设置中填写 B 站 Cookie）")

                val streamHeaders = buildMap {
                    put("User-Agent", DESKTOP_UA)
                    put("Referer", "https://live.bilibili.com/$realRoomId")
                    put("Origin", "https://live.bilibili.com")
                    if (customCookie.isNotEmpty()) put("Cookie", customCookie)
                }

                StreamResolveResult.Success(
                    streamUrl = flvCandidate.first,
                    headers = streamHeaders,
                    detail = "B站 RID=$realRoomId (${flvCandidate.second})"
                )
            }
        } catch (e: Exception) {
            StreamResolveResult.Error("B 站取流异常: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun pickBestBiliFlv(streams: kotlinx.serialization.json.JsonArray): Pair<String, String>? {
        val candidates = mutableListOf<Triple<Int, String, String>>() // priority, url, codecName
        for (streamEl in streams) {
            val streamObj = streamEl.jsonObject
            val protoName = streamObj["protocol_name"]?.jsonPrimitive?.content.orEmpty()
            val formats = streamObj["format"]?.jsonArray ?: continue
            for (fmtEl in formats) {
                val fmtObj = fmtEl.jsonObject
                val fmtName = fmtObj["format_name"]?.jsonPrimitive?.content.orEmpty()
                if (fmtName != "flv" && protoName != "http_stream") continue
                val codecs = fmtObj["codec"]?.jsonArray ?: continue
                for (codecEl in codecs) {
                    val codecObj = codecEl.jsonObject
                    val codecName = codecObj["codec_name"]?.jsonPrimitive?.content.orEmpty()
                    val baseUrl = codecObj["base_url"]?.jsonPrimitive?.content.orEmpty()
                    val urlInfos = codecObj["url_info"]?.jsonArray ?: continue
                    val firstInfo = urlInfos.firstOrNull()?.jsonObject ?: continue
                    val host = firstInfo["host"]?.jsonPrimitive?.content.orEmpty()
                    val extra = firstInfo["extra"]?.jsonPrimitive?.content.orEmpty()
                    if (host.isNotEmpty() && baseUrl.isNotEmpty()) {
                        val priority = when {
                            fmtName == "flv" && codecName == "avc" -> 0
                            fmtName == "flv" && codecName == "hevc" -> 1
                            else -> 2
                        }
                        candidates.add(Triple(priority, host + baseUrl + extra, "$fmtName/$codecName"))
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.let { it.second to it.third }
    }

    private fun fetchFreshDouyinCookie(roomId: String): String {
        val req = Request.Builder()
            .url("https://live.douyin.com/$roomId")
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://live.douyin.com/")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val cookies = resp.headers("Set-Cookie")
                    .mapNotNull { it.substringBefore(';').trim().takeIf { kv -> kv.contains('=') } }
                val raw = if (cookies.isEmpty()) "enter_pc_once=1" else (cookies + "enter_pc_once=1").joinToString("; ")
                sanitizeHeaderValue(raw)
            }
        }.getOrDefault("enter_pc_once=1")
    }

    private fun resolveDouyin(roomId: String, customCookie: String): StreamResolveResult {
        return try {
            val cookie = customCookie.ifEmpty { fetchFreshDouyinCookie(roomId) }
            val apiUrl = "https://live.douyin.com/webcast/room/web/enter/"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("aid", "6383")
                .addQueryParameter("app_name", "douyin_web")
                .addQueryParameter("live_id", "1")
                .addQueryParameter("device_platform", "web")
                .addQueryParameter("browser_language", "zh-CN")
                .addQueryParameter("browser_platform", "Win32")
                .addQueryParameter("browser_name", "Edge")
                .addQueryParameter("browser_version", "139.0.0.0")
                .addQueryParameter("is_need_double_stream", "false")
                .addQueryParameter("web_rid", roomId)
                .build()

            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://live.douyin.com/$roomId")
                .header("Cookie", cookie)
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return StreamResolveResult.Error("抖音取流 HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) {
                    return StreamResolveResult.Error("抖音返回空响应，请在设置中更新抖音 Cookie")
                }
                val root = json.parseToJsonElement(body).jsonObject
                val statusCode = root["status_code"]?.jsonPrimitive?.intOrNull ?: -1
                if (statusCode != 0) {
                    return StreamResolveResult.Absent("抖音直播间 $roomId 查询失败 (status_code=$statusCode)，可能需要填写有效抖音 Cookie")
                }
                val dataArr = root["data"]?.jsonObject?.get("data")?.jsonArray
                if (dataArr.isNullOrEmpty()) {
                    return StreamResolveResult.Absent("抖音直播间 $roomId 不存在或被风控拦截")
                }
                val roomData = dataArr[0].jsonObject
                val status = roomData["status"]?.jsonPrimitive?.intOrNull ?: -1
                if (status == 4) return StreamResolveResult.NotLive("抖音直播间 $roomId 当前未开播")
                if (status != 2) return StreamResolveResult.Error("抖音直播间状态异常 (status=$status)")

                val flvUrl = extractDouyinFlv(roomData)
                    ?: return StreamResolveResult.Error("未能从抖音响应中提取 FLV 流地址")

                StreamResolveResult.Success(
                    streamUrl = flvUrl,
                    headers = mapOf(
                        "User-Agent" to DESKTOP_UA,
                        "Referer" to "https://live.douyin.com/"
                    ),
                    detail = "抖音 RID=$roomId (FLV)"
                )
            }
        } catch (e: Exception) {
            StreamResolveResult.Error("抖音取流异常: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun extractDouyinFlv(roomData: JsonObject): String? {
        val streamUrl = roomData["stream_url"]?.jsonObject ?: return null

        fun parseStreamDataJson(rawStr: String): String? {
            val parsed = runCatching { json.parseToJsonElement(rawStr).jsonObject }.getOrNull() ?: return null
            val dataObj = parsed["data"]?.jsonObject ?: return null
            for (quality in listOf("origin", "full_hd1", "hd1", "sd1", "sd2")) {
                val flv = dataObj[quality]?.jsonObject
                    ?.get("main")?.jsonObject
                    ?.get("flv")?.jsonPrimitive?.content
                if (!flv.isNullOrBlank() && flv.toHttpUrlOrNull() != null) return flv
            }
            return null
        }

        streamUrl["pull_datas"]?.jsonObject?.values?.firstOrNull()?.jsonObject
            ?.get("stream_data")?.jsonPrimitive?.content
            ?.let { parseStreamDataJson(it) }
            ?.let { return it }

        streamUrl["live_core_sdk_data"]?.jsonObject
            ?.get("pull_data")?.jsonObject
            ?.get("stream_data")?.jsonPrimitive?.content
            ?.let { parseStreamDataJson(it) }
            ?.let { return it }

        streamUrl["flv_pull_url"]?.jsonObject?.values?.firstOrNull()?.jsonPrimitive?.content
            ?.takeIf { it.isNotBlank() && it.toHttpUrlOrNull() != null }
            ?.let { return it }

        return null
    }
}
