package com.denartes.nomad.cursor

class VolumeKeyChord(private val volumeUpKey: Int, private val volumeDownKey: Int) {
    private var volumeUpPressed = false
    private var volumeDownPressed = false
    val isActive: Boolean
        get() = volumeUpPressed && volumeDownPressed

    fun update(keyCode: Int, pressed: Boolean): Boolean {
        when (keyCode) {
            volumeUpKey -> volumeUpPressed = pressed
            volumeDownKey -> volumeDownPressed = pressed
        }
        return isActive
    }
}
