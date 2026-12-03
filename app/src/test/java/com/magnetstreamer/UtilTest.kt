package com.magnetstreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UtilTest {

    // Sintel, the open movie (a public test torrent).
    private val hex = "08ada5a7a6183aae1e09d831df6748d566095a10"

    @Test
    fun magnetHashFromHex() {
        assertEquals(hex, magnetHash("magnet:?xt=urn:btih:${hex.uppercase()}&dn=Sintel"))
    }

    @Test
    fun magnetHashFromBase32() {
        assertEquals(hex, magnetHash("magnet:?dn=Sintel&xt=urn:btih:BCW2LJ5GDA5K4HQJ3AY56Z2I2VTASWQQ"))
    }

    @Test
    fun magnetHashMissing() {
        assertNull(magnetHash("magnet:?dn=nothing"))
        assertNull(magnetHash("magnet:?xt=urn:btih:xyz"))
    }
}
