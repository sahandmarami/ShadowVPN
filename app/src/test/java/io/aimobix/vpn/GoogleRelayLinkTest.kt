package io.aimobix.vpn

import io.aimobix.vpn.engine.google.GoogleRelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoogleRelayLinkTest {
    private val id = "AKfycbx1234567890abcdefghijklmnopqrstuvwxyzABCDEFG_-xyz"

    @Test
    fun linkWithKey() {
        val k = "0123456789abcdef0123456789ABCDEF"
        val l = GoogleRelay.parseLink("https://script.google.com/macros/s/$id/exec#k=$k")!!
        assertEquals(id, l.id)
        assertEquals(k.lowercase(), l.key)
        assertEquals("https://script.google.com/macros/s/$id/exec#k=${k.lowercase()}", l.url())
    }

    @Test
    fun linkWithoutKeyAndList() {
        val l = GoogleRelay.parseLink("https://script.google.com/macros/s/$id/exec")!!
        assertEquals("", l.key)
        val list = GoogleRelay.parseLinks("https://script.google.com/macros/s/$id/exec\n https://script.google.com/macros/s/${id}2/exec#k=ffffffffffffffffffffffffffffffff , junk")
        assertEquals(2, list.size)
        assertEquals("ffffffffffffffffffffffffffffffff", list[1].key)
        assertEquals(list, GoogleRelay.parseLinks(GoogleRelay.encodeLinks(list)))
        assertNull(GoogleRelay.parseLink("https://example.com/"))
    }
}
