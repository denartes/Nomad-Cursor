package com.denartes.nomad.cursor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeKeyChordTest {
    @Test
    fun requiresBothKeysAndResetsWhenEitherIsReleased() {
        val chord = VolumeKeyChord(1, 2)
        assertFalse(chord.update(1, true))
        assertTrue(chord.update(2, true))
        assertFalse(chord.update(1, false))
        assertFalse(chord.update(2, false))
    }

    @Test
    fun repeatedKeyDownDoesNotCancelTheChord() {
        val chord = VolumeKeyChord(1, 2)
        chord.update(1, true)
        chord.update(2, true)
        assertTrue(chord.update(2, true))
    }
}
