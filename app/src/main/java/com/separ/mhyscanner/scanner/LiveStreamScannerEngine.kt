package com.separ.mhyscanner.scanner

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import com.separ.mhyscanner.model.LogLevel
import com.separ.mhyscanner.model.ScanStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private class RawYFrame(
    val yBytes: ByteArray,
    val width: Int,
    val height: Int
)

/**
 * Hardware-accelerated zero-buffer FLV live stream QR scanner.
 * Decodes via MediaCodec ByteBuffer/Image mode (COLOR_FormatYUV420Flexible, surface = null)
 * to avoid vendor-compressed UBWC gralloc surfaces on ImageReader, and scans the Y-plane directly.
 * Preview bitmaps are ONLY generated when previewEnabledProvider() returns true.
 */
class LiveStreamScannerEngine(
    private val streamClient: OkHttpClient,
    private val previewEnabledProvider: () -> Boolean,
    private val tryHarderProvider: () -> Boolean,
    private val maxScanFpsProvider: () -> Int,
    private val onStats: (ScanStats) -> Unit,
    private val onPreviewFrame: (Bitmap?) -> Unit,
    private val onLog: (LogLevel, String) -> Unit,
    private val onQrDetected: suspend (String) -> Boolean
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var activeCall: Call? = null

    fun stop() {
        running.set(false)
        activeCall?.cancel()
    }

    suspend fun run(
        scope: CoroutineScope,
        streamUrl: String,
        headers: Map<String, String>
    ) {
        running.set(true)
        val yBufferPool = ArrayBlockingQueue<ByteArray>(3)
        fun acquireYBuffer(size: Int): ByteArray {
            while (true) {
                val pooled = yBufferPool.poll() ?: return ByteArray(size)
                if (pooled.size == size) return pooled
            }
        }
        fun recycleYBuffer(buf: ByteArray) {
            yBufferPool.offer(buf)
        }

        val frameChannel = Channel<RawYFrame>(
            capacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
            onUndeliveredElement = { dropped -> recycleYBuffer(dropped.yBytes) }
        )
        val decodedCount = AtomicInteger(0)
        val scannedCount = AtomicInteger(0)
        val totalScanned = AtomicLong(0)
        val lastScanMs = AtomicLong(0)

        val currentResolution = AtomicReference("-")
        val currentCodecLabel = AtomicReference("-")

        var codec: MediaCodec? = null
        var scanJob: Job? = null
        var statsJob: Job? = null

        var lastPreviewAt = 0L
        var lastPreviewWasOn = false
        var lastWarnLogAt = 0L

        fun logWarnThrottled(msg: String) {
            val now = System.currentTimeMillis()
            if (now - lastWarnLogAt >= 5000L) {
                lastWarnLogAt = now
                onLog(LogLevel.WARN, msg)
            }
        }

        try {
            // 1. Periodic stats emitter
            statsJob = scope.launch(Dispatchers.Default) {
                while (isActive && running.get()) {
                    delay(1000L)
                    onStats(
                        ScanStats(
                            resolution = currentResolution.get(),
                            codec = currentCodecLabel.get(),
                            decodedFps = decodedCount.getAndSet(0),
                            scannedFps = scannedCount.getAndSet(0),
                            totalScanned = totalScanned.get(),
                            lastScanMs = lastScanMs.get()
                        )
                    )
                    if (!previewEnabledProvider() && lastPreviewWasOn) {
                        lastPreviewWasOn = false
                        onPreviewFrame(null)
                    }
                }
            }

            // 2. Dedicated QR scanner consumer (never blocks MediaCodec loop)
            scanJob = scope.launch(Dispatchers.Default) {
                val qrScanner = QrCodeScanner()
                for (frame in frameChannel) {
                    try {
                        if (!running.get()) break

                        val t0 = System.nanoTime()
                        val text = qrScanner.decodeYPlane(
                            frame.yBytes,
                            frame.width,
                            frame.height,
                            tryHarderProvider()
                        )
                        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                        lastScanMs.set(elapsedMs)
                        scannedCount.incrementAndGet()
                        totalScanned.incrementAndGet()

                        if (!text.isNullOrEmpty()) {
                            val shouldStop = onQrDetected(text)
                            if (shouldStop) {
                                stop()
                                break
                            }
                        }

                        // Optional preview bitmap generation (~2 FPS only when enabled)
                        val previewOn = previewEnabledProvider()
                        if (previewOn) {
                            lastPreviewWasOn = true
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastPreviewAt >= 500L) {
                                lastPreviewAt = nowMs
                                val bmp = QrCodeScanner.yPlaneToPreviewBitmap(
                                    frame.yBytes,
                                    frame.width,
                                    frame.height,
                                    maxWidth = 480
                                )
                                onPreviewFrame(bmp)
                            }
                        } else if (lastPreviewWasOn) {
                            lastPreviewWasOn = false
                            onPreviewFrame(null)
                        }
                    } finally {
                        recycleYBuffer(frame.yBytes)
                    }
                }
            }

            // 3. Connect HTTP-FLV stream
            onLog(LogLevel.INFO, "正在连接直播流...")
            val reqBuilder = Request.Builder().url(streamUrl)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            val call = streamClient.newCall(reqBuilder.build())
            activeCall = call

            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("直播流连接失败 (HTTP ${resp.code})")
                }
                val bodyStream = resp.body?.byteStream()
                    ?: throw IllegalStateException("直播流响应体为空")

                val demuxer = FlvDemuxer(BufferedInputStream(bodyStream, 64 * 1024))
                demuxer.readFlvHeader()
                onLog(LogLevel.INFO, "FLV 流已握手，等待关键帧并启动硬件解码器...")

                val bufferInfo = MediaCodec.BufferInfo()
                var waitingForKeyFrame = true
                var activeCodecType: VideoCodecType? = null
                var activeCsd0: ByteArray? = null
                var activeCsd1: ByteArray? = null
                var outputFormat: MediaFormat? = null
                var lastExtractTimeNs = 0L

                fun releaseDecoder() {
                    runCatching { codec?.stop() }
                    runCatching { codec?.release() }
                    codec = null
                    outputFormat = null
                }

                fun initDecoder(cfg: FlvVideoPacket.CodecConfig) {
                    releaseDecoder()
                    val format = MediaFormat.createVideoFormat(cfg.codec.mimeType, 1920, 1080)
                    format.setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    )
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.csd0))
                    if (cfg.csd1 != null) {
                        format.setByteBuffer("csd-1", ByteBuffer.wrap(cfg.csd1))
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }

                    val mc = MediaCodec.createDecoderByType(cfg.codec.mimeType)
                    mc.configure(format, null, null, 0)
                    mc.start()
                    codec = mc
                    activeCodecType = cfg.codec
                    activeCsd0 = cfg.csd0.copyOf()
                    activeCsd1 = cfg.csd1?.copyOf()
                    currentCodecLabel.set(cfg.codec.label)
                    waitingForKeyFrame = true
                    onLog(LogLevel.INFO, "硬件解码器就绪: ${cfg.codec.label} (YUV420 线性内存直出)")
                }

                fun drainOutput(mc: MediaCodec) {
                    while (true) {
                        val outIdx = mc.dequeueOutputBuffer(bufferInfo, 0L)
                        when {
                            outIdx >= 0 -> {
                                try {
                                    decodedCount.incrementAndGet()
                                    if (bufferInfo.size > 0 && running.get()) {
                                        val maxFps = maxScanFpsProvider().coerceIn(2, 30)
                                        val minIntervalNs = 1_000_000_000L / maxFps
                                        val nowNs = System.nanoTime()
                                        if (nowNs - lastExtractTimeNs >= minIntervalNs) {
                                            lastExtractTimeNs = nowNs
                                            val frame = extractYFrame(mc, outIdx, outputFormat, ::acquireYBuffer)
                                            if (frame != null) {
                                                currentResolution.set("${frame.width}x${frame.height}")
                                                if (frameChannel.trySend(frame).isFailure) {
                                                    recycleYBuffer(frame.yBytes)
                                                }
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                    logWarnThrottled("提取解码帧异常: ${e.message ?: e.javaClass.simpleName}")
                                } finally {
                                    mc.releaseOutputBuffer(outIdx, false)
                                }
                            }
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val fmt = mc.outputFormat
                                outputFormat = fmt
                                val (w, h) = resolveFormatSize(fmt)
                                if (w > 0 && h > 0) {
                                    currentResolution.set("${w}x${h}")
                                }
                                onLog(LogLevel.INFO, "视频流分辨率锁定: ${currentResolution.get()}")
                            }
                            else -> break
                        }
                    }
                }

                while (running.get() && scope.isActive) {
                    val pkt = demuxer.nextVideoPacket() ?: break
                    when (pkt) {
                        is FlvVideoPacket.CodecConfig -> {
                            val changed = codec == null ||
                                activeCodecType != pkt.codec ||
                                !activeCsd0.contentEquals(pkt.csd0) ||
                                !activeCsd1.contentEquals(pkt.csd1)
                            if (changed) {
                                if (codec != null) {
                                    onLog(LogLevel.INFO, "检测到视频编码参数变更，重建硬件解码器...")
                                }
                                initDecoder(pkt)
                            }
                        }

                        is FlvVideoPacket.Frame -> {
                            val mc = codec ?: continue
                            if (waitingForKeyFrame) {
                                if (!pkt.isKeyFrame) continue
                                waitingForKeyFrame = false
                            }

                            drainOutput(mc)

                            val inIdx = mc.dequeueInputBuffer(20_000L)
                            if (inIdx >= 0) {
                                val inBuf = mc.getInputBuffer(inIdx)
                                if (inBuf != null && inBuf.capacity() >= pkt.annexBData.size) {
                                    inBuf.clear()
                                    inBuf.put(pkt.annexBData)
                                    val flags = if (pkt.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                    mc.queueInputBuffer(inIdx, 0, pkt.annexBData.size, pkt.ptsUs, flags)
                                } else {
                                    logWarnThrottled("输入帧 (${pkt.annexBData.size}B) 超出解码器缓冲区容量 (${inBuf?.capacity() ?: 0}B)，已重置并等待下一个关键帧")
                                    runCatching { mc.flush() }
                                    waitingForKeyFrame = true
                                    continue
                                }
                            } else {
                                logWarnThrottled("解码器输入队列繁忙，已跳过当前帧并等待下一个关键帧以防花屏")
                                waitingForKeyFrame = true
                                continue
                            }

                            drainOutput(mc)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // Active stop() cancels the OkHttp call and closes the stream, causing IOException("Canceled") / SocketException.
            // Treat it as a normal exit when running is already false.
            if (running.get()) {
                throw e
            }
        } finally {
            running.set(false)
            activeCall?.cancel()
            activeCall = null
            frameChannel.close()
            scanJob?.cancel()
            statsJob?.cancel()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            onPreviewFrame(null)
        }
    }

    private fun resolveFormatSize(fmt: MediaFormat): Pair<Int, Int> {
        val rawW = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
        val rawH = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
        val hasCrop = fmt.containsKey("crop-left") && fmt.containsKey("crop-right") &&
            fmt.containsKey("crop-top") && fmt.containsKey("crop-bottom")
        return if (hasCrop) {
            val w = fmt.getInteger("crop-right") - fmt.getInteger("crop-left") + 1
            val h = fmt.getInteger("crop-bottom") - fmt.getInteger("crop-top") + 1
            w to h
        } else {
            rawW to rawH
        }
    }

    private fun extractYFrame(
        codec: MediaCodec,
        outIdx: Int,
        outputFormat: MediaFormat?,
        bufferProvider: (Int) -> ByteArray
    ): RawYFrame? {
        // Path 1: Standard linear YUV Image from MediaCodec
        val image = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
        if (image != null) {
            try {
                val crop = image.cropRect
                val left = crop.left.coerceIn(0, image.width)
                val top = crop.top.coerceIn(0, image.height)
                val w = crop.width().coerceAtMost(image.width - left)
                val h = crop.height().coerceAtMost(image.height - top)
                if (w <= 0 || h <= 0) return null

                val yPlane = image.planes[0]
                val buf = yPlane.buffer.duplicate()
                val rowStride = yPlane.rowStride
                val pixelStride = yPlane.pixelStride
                val yBytes = bufferProvider(w * h)

                if (pixelStride == 1) {
                    if (left == 0 && top == 0 && rowStride == w && buf.remaining() >= w * h) {
                        buf.position(0)
                        buf.get(yBytes, 0, w * h)
                    } else {
                        var dst = 0
                        for (row in 0 until h) {
                            val srcPos = (top + row) * rowStride + left
                            if (srcPos + w > buf.limit()) break
                            buf.position(srcPos)
                            buf.get(yBytes, dst, w)
                            dst += w
                        }
                    }
                } else {
                    var dst = 0
                    for (row in 0 until h) {
                        val rowBase = (top + row) * rowStride + left * pixelStride
                        for (col in 0 until w) {
                            val idx = rowBase + col * pixelStride
                            if (idx < buf.limit()) {
                                yBytes[dst] = buf.get(idx)
                            }
                            dst++
                        }
                    }
                }
                return RawYFrame(yBytes, w, h)
            } finally {
                image.close()
            }
        }

        // Path 2: Fallback direct ByteBuffer Y-plane read
        val fmt = outputFormat ?: return null
        val buf = codec.getOutputBuffer(outIdx)?.duplicate() ?: return null
        val rawW = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else return null
        val rawH = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else return null
        val stride = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) fmt.getInteger(MediaFormat.KEY_STRIDE) else rawW
        val left = if (fmt.containsKey("crop-left")) fmt.getInteger("crop-left") else 0
        val top = if (fmt.containsKey("crop-top")) fmt.getInteger("crop-top") else 0
        val (w, h) = resolveFormatSize(fmt)
        if (w <= 0 || h <= 0 || stride <= 0) return null

        val yBytes = bufferProvider(w * h)
        var dst = 0
        for (row in 0 until h) {
            val srcPos = (top + row) * stride + left
            if (srcPos + w > buf.limit()) break
            buf.position(srcPos)
            buf.get(yBytes, dst, w)
            dst += w
        }
        return RawYFrame(yBytes, w, h)
    }
}
