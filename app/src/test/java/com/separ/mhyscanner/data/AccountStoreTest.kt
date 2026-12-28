package com.separ.mhyscanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AccountStoreTest {
    @Test
    fun parseMhyCookie_acceptsStandardFields() {
        val parsed = AccountStore.parseMhyCookie("stoken=v2_abc123; stuid=10001; mid=mid_xyz")
        assertNotNull(parsed)
        assertEquals("10001", parsed!!.uid)
        assertEquals("mid_xyz", parsed.mid)
        assertEquals("v2_abc123", parsed.stoken)
    }

    @Test
    fun parseMhyCookie_acceptsAliasFieldsAndWhitespace() {
        val parsed = AccountStore.parseMhyCookie("  account_id = 20002 ; stoken_v2 = v2_tok=with=eq ; mid = m999 ; extra=1 ")
        assertNotNull(parsed)
        assertEquals("20002", parsed!!.uid)
        assertEquals("m999", parsed.mid)
        assertEquals("v2_tok=with=eq", parsed.stoken)
    }

    @Test
    fun parseMhyCookie_returnsNullWhenMissingRequiredKey() {
        assertNull(AccountStore.parseMhyCookie("stoken=v2_abc; stuid=10001"))
        assertNull(AccountStore.parseMhyCookie("stuid=10001; mid=mid_xyz"))
        assertNull(AccountStore.parseMhyCookie(""))
    }
}
