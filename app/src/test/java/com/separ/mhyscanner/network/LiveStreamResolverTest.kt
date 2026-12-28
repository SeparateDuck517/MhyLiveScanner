package com.separ.mhyscanner.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveStreamResolverTest {
    @Test
    fun sanitizeHeaderValue_stripsCrlfAndNonAscii() {
        val raw = " SESSDATA=abc123;\r\nX-Injected: evil; 中文值=1 \n"
        assertEquals("SESSDATA=abc123;X-Injected: evil; =1", LiveStreamResolver.sanitizeHeaderValue(raw))
    }

    @Test
    fun extractRoomDigits_handlesDigitsAndUrls() {
        assertEquals("21452505", LiveStreamResolver.extractRoomDigits("21452505"))
        assertEquals("21452505", LiveStreamResolver.extractRoomDigits("https://live.bilibili.com/21452505?from=search"))
        assertEquals("80017709309", LiveStreamResolver.extractRoomDigits("https://live.douyin.com/80017709309"))
        assertNull(LiveStreamResolver.extractRoomDigits("not-a-room"))
    }
}
