package com.separ.mhyscanner.scanner

import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

enum class VideoCodecType(val mimeType: String, val label: String) {
    AVC(MediaFormat.MIMETYPE_VIDEO_AVC, "H.264/AVC"),
    HEVC(MediaFormat.MIMETYPE_VIDEO_HEVC, "H.265/HEVC")
}

sealed interface FlvVideoPacket {
    data class CodecConfig(
        val codec: VideoCodecType,
        val csd0: ByteArray,
        val csd1: ByteArray?,
        val nalLengthSize: Int
    ) : FlvVideoPacket

    data class Frame(
        val codec: VideoCodecType,
        val annexBData: ByteArray,
        val ptsUs: Long,
        val isKeyFrame: Boolean
    ) : FlvVideoPacket
}

/**
 * Lightweight zero-buffer HTTP-FLV video demuxer supporting H.264 (AVC) and H.265 (HEVC, both legacy codecId=12 and Enhanced FLV hvc1).
 */
class FlvDemuxer(private val input: InputStream) {
    private val headerBuf = ByteArray(15)
    private val skipSink = ByteArray(4096)
    private var nalLengthSize = 4
    private var currentCodec: VideoCodecType? = null

    fun readFlvHeader() {
        readFully(headerBuf, 0, 9)
        if (headerBuf[0] != 'F'.code.toByte() ||
            headerBuf[1] != 'L'.code.toByte() ||
            headerBuf[2] != 'V'.code.toByte()
        ) {
            throw IllegalStateException("输入流不是有效的 FLV 格式")
        }
        val dataOffset = readInt32BE(headerBuf, 5)
        if (dataOffset > 9) {
            skipFully((dataOffset - 9).toLong())
        }
    }

    fun nextVideoPacket(): FlvVideoPacket? {
        while (true) {
            // PreviousTagSize (4) + TagHeader (11) = 15 bytes
            if (!readFullyOrEof(headerBuf, 0, 15)) {
                return null
            }
            val tagType = headerBuf[4].toInt() and 0xFF
            val dataSize = ((headerBuf[5].toInt() and 0xFF) shl 16) or
                ((headerBuf[6].toInt() and 0xFF) shl 8) or
                (headerBuf[7].toInt() and 0xFF)
            val tsLower = ((headerBuf[8].toInt() and 0xFF) shl 16) or
                ((headerBuf[9].toInt() and 0xFF) shl 8) or
                (headerBuf[10].toInt() and 0xFF)
            val tsUpper = headerBuf[11].toInt() and 0xFF
            val dtsMs = ((tsUpper shl 24) or tsLower).toLong() and 0xFFFFFFFFL

            if (dataSize <= 0) continue

            if (tagType != 9) {
                skipFully(dataSize.toLong())
                continue
            }

            if (dataSize > MAX_VIDEO_TAG_SIZE) {
                throw IllegalStateException("FLV 视频帧体积异常 (${dataSize} B)，已中止读取防止内存溢出")
            }

            val payload = ByteArray(dataSize)
            readFully(payload, 0, dataSize)
            val parsed = parseVideoTag(payload, dtsMs)
            if (parsed != null) return parsed
        }
    }

    private fun parseVideoTag(data: ByteArray, dtsMs: Long): FlvVideoPacket? {
        if (data.size < 5) return null
        val b0 = data[0].toInt() and 0xFF
        val isExHeader = (b0 and 0x80) != 0

        if (!isExHeader) {
            val frameType = (b0 ushr 4) and 0x0F
            val codecId = b0 and 0x0F
            val codec = when (codecId) {
                7 -> VideoCodecType.AVC
                12 -> VideoCodecType.HEVC
                else -> return null
            }
            val packetType = data[1].toInt() and 0xFF
            val ctsMs = readSignedInt24BE(data, 2)
            val ptsUs = ((dtsMs + ctsMs).coerceAtLeast(0L)) * 1000L

            return when (packetType) {
                0 -> parseSequenceHeader(codec, data, 5)
                1 -> {
                    val annexB = convertLengthPrefixedToAnnexB(data, 5, nalLengthSize)
                    if (annexB.isEmpty()) null else FlvVideoPacket.Frame(
                        codec = codec,
                        annexBData = annexB,
                        ptsUs = ptsUs,
                        isKeyFrame = frameType == 1
                    )
                }
                else -> null
            }
        } else {
            // Enhanced RTMP / FLV video header
            val frameType = (b0 ushr 4) and 0x07
            val packetType = b0 and 0x0F
            val fourCc = String(data, 1, 4, Charsets.US_ASCII)
            val codec = when (fourCc) {
                "avc1" -> VideoCodecType.AVC
                "hvc1" -> VideoCodecType.HEVC
                else -> return null
            }
            return when (packetType) {
                0 -> parseSequenceHeader(codec, data, 5)
                1 -> {
                    if (data.size < 8) return null
                    val ctsMs = readSignedInt24BE(data, 5)
                    val ptsUs = ((dtsMs + ctsMs).coerceAtLeast(0L)) * 1000L
                    val annexB = convertLengthPrefixedToAnnexB(data, 8, nalLengthSize)
                    if (annexB.isEmpty()) null else FlvVideoPacket.Frame(
                        codec = codec,
                        annexBData = annexB,
                        ptsUs = ptsUs,
                        isKeyFrame = frameType == 1
                    )
                }
                3 -> {
                    val ptsUs = dtsMs * 1000L
                    val annexB = convertLengthPrefixedToAnnexB(data, 5, nalLengthSize)
                    if (annexB.isEmpty()) null else FlvVideoPacket.Frame(
                        codec = codec,
                        annexBData = annexB,
                        ptsUs = ptsUs,
                        isKeyFrame = frameType == 1
                    )
                }
                else -> null
            }
        }
    }

    private fun parseSequenceHeader(codec: VideoCodecType, data: ByteArray, offset: Int): FlvVideoPacket.CodecConfig? {
        currentCodec = codec
        return when (codec) {
            VideoCodecType.AVC -> parseAvcConfig(data, offset)
            VideoCodecType.HEVC -> parseHevcConfig(data, offset)
        }
    }

    private fun parseAvcConfig(data: ByteArray, offset: Int): FlvVideoPacket.CodecConfig? {
        if (data.size < offset + 7) return null
        nalLengthSize = ((data[offset + 4].toInt() and 0x03) + 1).coerceIn(1, 4)
        var pos = offset + 5
        val numSps = data[pos++].toInt() and 0x1F
        val spsOut = ByteArrayOutputStream()
        for (i in 0 until numSps) {
            if (pos + 2 > data.size) return null
            val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            if (pos + len > data.size) return null
            spsOut.write(START_CODE)
            spsOut.write(data, pos, len)
            pos += len
        }
        if (pos >= data.size) return null
        val numPps = data[pos++].toInt() and 0xFF
        val ppsOut = ByteArrayOutputStream()
        for (i in 0 until numPps) {
            if (pos + 2 > data.size) return null
            val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            if (pos + len > data.size) return null
            ppsOut.write(START_CODE)
            ppsOut.write(data, pos, len)
            pos += len
        }
        val csd0 = spsOut.toByteArray()
        val csd1 = ppsOut.toByteArray()
        if (csd0.isEmpty()) return null
        return FlvVideoPacket.CodecConfig(
            codec = VideoCodecType.AVC,
            csd0 = csd0,
            csd1 = if (csd1.isEmpty()) null else csd1,
            nalLengthSize = nalLengthSize
        )
    }

    private fun parseHevcConfig(data: ByteArray, offset: Int): FlvVideoPacket.CodecConfig? {
        if (data.size < offset + 23) return null
        nalLengthSize = ((data[offset + 21].toInt() and 0x03) + 1).coerceIn(1, 4)
        val numArrays = data[offset + 22].toInt() and 0xFF
        var pos = offset + 23
        val csdOut = ByteArrayOutputStream()
        for (i in 0 until numArrays) {
            if (pos + 3 > data.size) return null
            pos += 1 // array_completeness + NAL_unit_type
            val numNalus = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            for (j in 0 until numNalus) {
                if (pos + 2 > data.size) return null
                val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                pos += 2
                if (pos + len > data.size) return null
                csdOut.write(START_CODE)
                csdOut.write(data, pos, len)
                pos += len
            }
        }
        val csd0 = csdOut.toByteArray()
        if (csd0.isEmpty()) return null
        return FlvVideoPacket.CodecConfig(
            codec = VideoCodecType.HEVC,
            csd0 = csd0,
            csd1 = null,
            nalLengthSize = nalLengthSize
        )
    }

    private fun convertLengthPrefixedToAnnexB(data: ByteArray, startOffset: Int, lenSize: Int): ByteArray {
        val out = ByteArrayOutputStream(data.size - startOffset + 16)
        var pos = startOffset
        while (pos + lenSize <= data.size) {
            var nalLen = 0
            for (i in 0 until lenSize) {
                nalLen = (nalLen shl 8) or (data[pos + i].toInt() and 0xFF)
            }
            pos += lenSize
            if (nalLen <= 0 || pos + nalLen > data.size) break
            out.write(START_CODE)
            out.write(data, pos, nalLen)
            pos += nalLen
        }
        return out.toByteArray()
    }

    private fun readFully(buf: ByteArray, offset: Int, len: Int) {
        if (!readFullyOrEof(buf, offset, len)) {
            throw EOFException("FLV 流已结束")
        }
    }

    private fun readFullyOrEof(buf: ByteArray, offset: Int, len: Int): Boolean {
        var read = 0
        while (read < len) {
            val n = input.read(buf, offset + read, len - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun skipFully(bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val toRead = minOf(remaining, skipSink.size.toLong()).toInt()
            val n = input.read(skipSink, 0, toRead)
            if (n < 0) throw EOFException("跳过 FLV Tag 时流结束")
            remaining -= n
        }
    }

    private fun readInt32BE(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)
    }

    private fun readSignedInt24BE(buf: ByteArray, off: Int): Int {
        val v = ((buf[off].toInt() and 0xFF) shl 16) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            (buf[off + 2].toInt() and 0xFF)
        return if ((v and 0x800000) != 0) v or -0x1000000 else v
    }

    companion object {
        private val START_CODE = byteArrayOf(0, 0, 0, 1)
        private const val MAX_VIDEO_TAG_SIZE = 8 * 1024 * 1024
    }
}
