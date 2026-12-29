// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.view.KeyEvent

/**
 * Mapa Android keyCode -> keysym X11/RFB (función pura, testeada en CoreTest).
 * Los caracteres imprimibles llegan por unicodeChar; este mapa cubre las
 * teclas de control y los modificadores.
 */
object Keymap {

    // Keysyms X11 estándar (públicos, no copiados de ningún código).
    const val XK_BACKSPACE = 0xFF08
    const val XK_TAB = 0xFF09
    const val XK_ENTER = 0xFF0D
    const val XK_ESCAPE = 0xFF1B
    const val XK_HOME = 0xFF50
    const val XK_LEFT = 0xFF51
    const val XK_UP = 0xFF52
    const val XK_RIGHT = 0xFF53
    const val XK_DOWN = 0xFF54
    const val XK_PAGE_UP = 0xFF55
    const val XK_PAGE_DOWN = 0xFF56
    const val XK_END = 0xFF57
    const val XK_INSERT = 0xFF63
    const val XK_DELETE = 0xFFFF
    const val XK_F1 = 0xFFBE
    const val XK_SHIFT_L = 0xFFE1
    const val XK_CTRL_L = 0xFFE3
    const val XK_ALT_L = 0xFFE9
    const val XK_SUPER_L = 0xFFEB

    /** Teclas de control por keyCode de Android. */
    private val controlKeys = mapOf(
        KeyEvent.KEYCODE_ENTER to XK_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER to XK_ENTER,
        KeyEvent.KEYCODE_DPAD_CENTER to XK_ENTER,
        KeyEvent.KEYCODE_DEL to XK_BACKSPACE,
        KeyEvent.KEYCODE_TAB to XK_TAB,
        KeyEvent.KEYCODE_ESCAPE to XK_ESCAPE,
        KeyEvent.KEYCODE_BACK to XK_ESCAPE,
        KeyEvent.KEYCODE_DPAD_LEFT to XK_LEFT,
        KeyEvent.KEYCODE_DPAD_UP to XK_UP,
        KeyEvent.KEYCODE_DPAD_RIGHT to XK_RIGHT,
        KeyEvent.KEYCODE_DPAD_DOWN to XK_DOWN,
        KeyEvent.KEYCODE_MOVE_HOME to XK_HOME,
        KeyEvent.KEYCODE_MOVE_END to XK_END,
        KeyEvent.KEYCODE_PAGE_UP to XK_PAGE_UP,
        KeyEvent.KEYCODE_PAGE_DOWN to XK_PAGE_DOWN,
        KeyEvent.KEYCODE_FORWARD_DEL to XK_DELETE,
        KeyEvent.KEYCODE_INSERT to XK_INSERT,
        KeyEvent.KEYCODE_SPACE to 0x20,
        KeyEvent.KEYCODE_F1 to XK_F1,
        KeyEvent.KEYCODE_F2 to XK_F1 + 1,
        KeyEvent.KEYCODE_F3 to XK_F1 + 2,
        KeyEvent.KEYCODE_F4 to XK_F1 + 3,
        KeyEvent.KEYCODE_F5 to XK_F1 + 4,
        KeyEvent.KEYCODE_F6 to XK_F1 + 5,
        KeyEvent.KEYCODE_F7 to XK_F1 + 6,
        KeyEvent.KEYCODE_F8 to XK_F1 + 7,
        KeyEvent.KEYCODE_F9 to XK_F1 + 8,
        KeyEvent.KEYCODE_F10 to XK_F1 + 9,
        KeyEvent.KEYCODE_F11 to XK_F1 + 10,
        KeyEvent.KEYCODE_F12 to XK_F1 + 11,
    )

    /** ¿Es una tecla modificadora que hay que pulsar/soltar como keysym? */
    fun modifierKeysym(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> XK_SHIFT_L
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> XK_CTRL_L
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> XK_ALT_L
        KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> XK_SUPER_L
        else -> null
    }

    /**
     * Keysym de una tecla: primero unicodeChar (letras/números/símbolos,
     * ya con el caso correcto), luego el mapa de control, luego null.
     */
    fun keysym(keyCode: Int, unicodeChar: Int): Int? {
        if (unicodeChar != 0) {
            val ch = unicodeChar.toChar()
            if (ch.code in 0x20..0x7E) return ch.code // ASCII imprimible
        }
        return controlKeys[keyCode]
    }
}
