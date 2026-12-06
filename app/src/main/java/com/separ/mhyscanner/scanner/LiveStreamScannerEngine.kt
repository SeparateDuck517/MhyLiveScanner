package com.separ.mhyscanner.scanner

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.separ.mhyscanner.model.LogLevel
import com.separ.mhyscanner.model.ScanStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private class RawYFrame(
    val yBytes: ByteArray,
    val width: Int,
    val height: Int
)

/**
 * Hardware-accelerated zero-buffer FLV live stream QR scanner.
 * Decodes frames via MediaCodec -> ImageReader (YUV_420_888) and scans Y-plane directly.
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
        val frameChannel = Channel<RawYFrame>(capacity = Channel.CONFLATED)
        val decodedCount = AtomicInteger(0)
        val scannedCount = AtomicInteger(0)
        val totalScanned = AtomicLong(0)
        val lastScanMs = AtomicLong(0)
        var currentResolution = "-"
        var currentCodecLabel = "-"

        val readerThread = HandlerThread("FlvImageReader").apply { start() }
        val readerHandler = Handler(readerThread.looper)

        var imageReader: ImageReader? = null
        var codec: MediaCodec? = null
        var scanJob: Job? = null
        var statsJob: Job? = null

        var lastPreviewAt = 0L
        var lastPreviewWasOn = false

        try {
            // 1. Periodic stats emitter
            statsJob = scope.launch(Dispatchers.Default) {
                while (isActive && running.get()) {
                    kotlinx.coroutines.delay(1000L)
                    onStats(
                        ScanStats(
                            resolution = currentResolution,
                            codec = currentCodecLabel,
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

            // 2. Dedicated QR scanner consumer (never blocks MediaCodec output)
            scanJob = scope.launch(Dispatchers.Default) {
                val qrScanner = QrCodeScanner()
                var lastScanTimeNs = 0L
                for (frame in frameChannel) {
                    if (!running.get()) break
                    val maxFps = maxScanFpsProvider().coerceIn(2, 30)
                    val minIntervalNs = 1_000_000_000L / maxFps
                    val nowNs = System.nanoTime()
                    if (nowNs - lastScanTimeNs < minIntervalNs) {
                        continue
                    }
                    lastScanTimeNs = nowNs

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

                fun releaseDecoder() {
                    runCatching { codec?.stop() }
                    runCatching { codec?.release() }
                    codec = null
                    runCatching { imageReader?.close() }
                    imageReader = null
                }

                fun initDecoder(cfg: FlvVideoPacket.CodecConfig) {
                    releaseDecoder()
                    val reader = ImageReader.newInstance(1920, 1080, ImageFormat.YUV_420_888, 3)
                    reader.setOnImageAvailableListener({ r ->
                        val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            decodedCount.incrementAndGet()
                            val w = image.width
                            val h = image.height
                            currentResolution = "${w}x${h}"
                            val yPlane = image.planes[0]
                            val rowStride = yPlane.rowStride
                            val buffer = yPlane.buffer
                            val yBytes = ByteArray(w * h)
                            if (rowStride == w) {
                                buffer.get(yBytes, 0, w * h)
                            } else {
                                var dstPos = 0
                                for (row in 0 until h) {
                                    buffer.position(row * rowStride)
                                    buffer.get(yBytes, dstPos, w)
                                    dstPos += w
                                }
                            }
                            frameChannel.trySend(RawYFrame(yBytes, w, h))
                        } catch (_: Exception) {
                        } finally {
                            image.close()
                        }
                    }, readerHandler)

                    val format = MediaFormat.createVideoFormat(cfg.codec.mimeType, 1920, 1080)
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.csd0))
                    if (cfg.csd1 != null) {
                        format.setByteBuffer("csd-1", ByteBuffer.wrap(cfg.csd1))
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }

                    val mc = MediaCodec.createDecoderByType(cfg.codec.mimeType)
                    mc.configure(format, reader.surface, null, 0)
                    mc.start()
                    imageReader = reader
                    codec = mc
                    activeCodecType = cfg.codec
                    currentCodecLabel = cfg.codec.label
                    waitingForKeyFrame = true
                    onLog(LogLevel.INFO, "硬件解码器就绪: ${cfg.codec.label} (低延迟直出 YUV)")
                }

                while (running.get() && scope.isActive) {
                    val pkt = demuxer.nextVideoPacket() ?: break
                    when (pkt) {
                        is FlvVideoPacket.CodecConfig -> {
                            if (codec == null || activeCodecType != pkt.codec) {
                                initDecoder(pkt)
                            }
                        }

                        is FlvVideoPacket.Frame -> {
                            val mc = codec ?: continue
                            if (waitingForKeyFrame) {
                                if (!pkt.isKeyFrame) continue
                                waitingForKeyFrame = false
                            }

                            // Drain any ready output buffers first to avoid stalls
                            drainOutput(mc, bufferInfo)

                            val inIdx = mc.dequeueInputBuffer(20_000L)
                            if (inIdx >= 0) {
                                val inBuf = mc.getInputBuffer(inIdx)
                                if (inBuf != null && inBuf.capacity() >= pkt.annexBData.size) {
                                    inBuf.clear()
                                    inBuf.put(pkt.annexBData)
                                    val flags = if (pkt.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                    mc.queueInputBuffer(inIdx, 0, pkt.annexBData.size, pkt.ptsUs, flags)
                                } else {
                                    mc.queueInputBuffer(inIdx, 0, 0, pkt.ptsUs, 0)
                                }
                            }

                            drainOutput(mc, bufferInfo)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            running.set(false)
            activeCall?.cancel()
            activeCall = null
            frameChannel.close()
            scanJob?.cancel()
            statsJob?.cancel()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { imageReader?.close() }
            readerThread.quitSafely()
            onPreviewFrame(null)
        }
    }

    private fun drainOutput(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 0L)
            if (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true)
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue
            } else {
                break
            }
        }
    }
}
