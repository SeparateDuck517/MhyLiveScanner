package com.separ.mhyscanner.scanner

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class FlvDemuxerTest {
    private fun writeFlvTag(out: ByteArrayOutputStream, tagType: Int, timestampMs: Int, payload: ByteArray) {
        // PreviousTagSize (4 bytes, placeholder 0)
        out.write(byteArrayOf(0, 0, 0, 0))
        // TagType (1)
        out.write(tagType)
        // DataSize (3 BE)
        val size = payload.size
        out.write((size ushr 16) and 0xFF)
        out.write((size ushr 8) and 0xFF)
        out.write(size and 0xFF)
        // Timestamp lower (3 BE) + upper (1)
        out.write((timestampMs ushr 16) and 0xFF)
        out.write((timestampMs ushr 8) and 0xFF)
        out.write(timestampMs and 0xFF)
        out.write((timestampMs ushr 24) and 0xFF)
        // StreamID (3)
        out.write(byteArrayOf(0, 0, 0))
        out.write(payload)
    }

    @Test
    fun demuxer_parsesAvcSequenceHeaderAndKeyframe() {
        val stream = ByteArrayOutputStream()
        // FLV header (9 bytes)
        stream.write(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 1, 0, 0, 0, 9))

        // AVC sequence header tag (keyframe=1, codecId=7 -> 0x17, packetType=0, cts=0)
        val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C)
        val seqPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x17, 0x00, 0x00, 0x00, 0x00))
            // AVCDecoderConfigurationRecord
            write(byteArrayOf(0x01, 0x42, 0x00, 0x1F, 0xFF.toByte())) // nalLengthSize = 4
            write(0xE1) // numSps = 1
            write(byteArrayOf(0x00, sps.size.toByte()))
            write(sps)
            write(0x01) // numPps = 1
            write(byteArrayOf(0x00, pps.size.toByte()))
            write(pps)
        }.toByteArray()
        writeFlvTag(stream, 9, 0, seqPayload)

        // AVC keyframe NAL tag (packetType=1, cts=40ms)
        val nal = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte())
        val framePayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x17, 0x01, 0x00, 0x00, 0x28))
            write(byteArrayOf(0x00, 0x00, 0x00, nal.size.toByte()))
            write(nal)
        }.toByteArray()
        writeFlvTag(stream, 9, 100, framePayload)

        val demuxer = FlvDemuxer(ByteArrayInputStream(stream.toByteArray()))
        demuxer.readFlvHeader()

        val cfg = demuxer.nextVideoPacket() as? FlvVideoPacket.CodecConfig
        assertNotNull(cfg)
        assertEquals(VideoCodecType.AVC, cfg!!.codec)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + sps, cfg.csd0)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + pps, cfg.csd1)

        val frame = demuxer.nextVideoPacket() as? FlvVideoPacket.Frame
        assertNotNull(frame)
        assertTrue(frame!!.isKeyFrame)
        assertEquals(140_000L, frame.ptsUs)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + nal, frame.annexBData)
    }

    @Test
    fun demuxer_rejectsOversizedVideoTag() {
        val stream = ByteArrayOutputStream()
        stream.write(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 1, 0, 0, 0, 9))
        // PreviousTagSize(4) + TagType(9) + DataSize(0x900000 = 9MB > 8MB limit) + TS(4) + StreamID(3)
        stream.write(byteArrayOf(0, 0, 0, 0, 9, 0x90.toByte(), 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0))

        val demuxer = FlvDemuxer(ByteArrayInputStream(stream.toByteArray()))
        demuxer.readFlvHeader()
        assertThrows(IllegalStateException::class.java) {
            demuxer.nextVideoPacket()
        }
    }
}
