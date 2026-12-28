package com.separ.mhyscanner.network

import com.separ.mhyscanner.model.GameType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MhyApiClientTest {
    @Test
    fun parseGameQrCode_parsesStructuredBizKeyUrl() {
        val qr = "https://user.mihoyo.com/qr_code_in_game.html?app_id=4&biz_key=hk4e_cn&ticket=65f1a2b3c4d5e6f7a8b9c0d1"
        val parsed = MhyApiClient.parseGameQrCode(qr)
        assertNotNull(parsed)
        assertEquals(GameType.GENSHIN, parsed!!.gameType)
        assertEquals("65f1a2b3c4d5e6f7a8b9c0d1", parsed.ticket)
    }

    @Test
    fun parseGameQrCode_parsesAppIdWhenBizKeyMissing() {
        val qr = "https://user.mihoyo.com/qr_code_in_game.html?ticket=aaaabbbbccccddddeeeeffff&app_id=12"
        val parsed = MhyApiClient.parseGameQrCode(qr)
        assertNotNull(parsed)
        assertEquals(GameType.ZZZ, parsed!!.gameType)
        assertEquals("aaaabbbbccccddddeeeeffff", parsed.ticket)
    }

    @Test
    fun parseGameQrCode_rejectsShortOrUnrelatedText() {
        assertNull(MhyApiClient.parseGameQrCode("https://example.com"))
        assertNull(MhyApiClient.parseGameQrCode("https://example.com/path?foo=bar&baz=123456789012345678901234567890"))
    }

    @Test
    fun extractPassportParams_extractsTicketAndTokenTypes() {
        val url = "https://user.mihoyo.com/login-platform/index.html?tk=my_ticket_123&token_types=1,2,4#hash"
        val (tk, types) = MhyApiClient.extractPassportParams(url)
        assertEquals("my_ticket_123", tk)
        assertEquals(listOf("1", "2", "4"), types)
    }

    @Test
    fun extractPassportParams_throwsWhenTicketMissing() {
        assertThrows(IllegalStateException::class.java) {
            MhyApiClient.extractPassportParams("https://user.mihoyo.com/login-platform/index.html?token_types=1")
        }
    }
}
