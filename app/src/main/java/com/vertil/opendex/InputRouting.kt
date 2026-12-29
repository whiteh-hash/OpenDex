// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.view.KeyEvent

/**
 * Encaminamiento de entrada Android -> RFB (puntero, rueda, teclado).
 *
 * RFB no tiene "modificadores persistentes": se envían como keysyms normales
 * (Ctrl abajo, 'c', Ctrl arriba). Este enrutador mantiene el estado de los
 * modificadores para poder liberarlos todos al perder el foco.
 */
class InputRouting(private val client: RfbClient) {

    private val pressedKeysyms = mutableSetOf<Int>()
    private val activeModifiers = mutableSetOf<Int>()

    // ------------------------------------------------------------- teclas

    /** Procesa un KeyEvent; devuelve true si se consumió. */
    fun onKey(event: KeyEvent): Boolean {
        val modifier = Keymap.modifierKeysym(event.keyCode)
        if (modifier != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (modifier !in activeModifiers) {
                    activeModifiers.add(modifier)
                    client.sendKeyEvent(down = true, keysym = modifier)
                } else if (event.repeatCount == 0) {
                    client.sendKeyEvent(down = true, keysym = modifier)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                activeModifiers.remove(modifier)
                client.sendKeyEvent(down = false, keysym = modifier)
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) {
            return false
        }
        val unicode = if (event.action == KeyEvent.ACTION_DOWN) {
            event.unicodeChar
        } else {
            // En UP no hay unicodeChar fiable: reconstruimos con el mapa de
            // la última tecla DOWN (guardada abajo).
            lastUnicode[event.keyCode] ?: 0
        }
        val ks = Keymap.keysym(event.keyCode, unicode) ?: return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            lastUnicode[event.keyCode] = event.unicodeChar
            if (ks !in pressedKeysyms) {
                pressedKeysyms.add(ks)
                client.sendKeyEvent(down = true, keysym = ks)
            }
        } else {
            pressedKeysyms.remove(ks)
            lastUnicode.remove(event.keyCode)
            client.sendKeyEvent(down = false, keysym = ks)
        }
        return true
    }

    private val lastUnicode = mutableMapOf<Int, Int>()

    /** Libera TODO (pérdida de foco / cierre): evita teclas pegadas. */
    fun releaseAll() {
        pressedKeysyms.toList().forEach { client.sendKeyEvent(down = false, keysym = it) }
        pressedKeysyms.clear()
        activeModifiers.toList().forEach { client.sendKeyEvent(down = false, keysym = it) }
        activeModifiers.clear()
        lastUnicode.clear()
    }

    // ----------------------------------------------------------- puntero

    // buttonMask RFB: bit0 izq, bit1 medio, bit2 der, bit3 rueda arriba,
    // bit4 rueda abajo, bit5/6 rueda horizontal.
    fun pointerMask(left: Boolean, middle: Boolean, right: Boolean): Int =
        (if (left) 1 else 0) or (if (middle) 2 else 0) or (if (right) 4 else 0)

    /** Movimiento/botones; coordenadas YA escaladas al framebuffer. */
    fun onPointer(mask: Int, xFb: Int, yFb: Int) {
        client.sendPointerEvent(mask, xFb, yFb)
    }

    /** Pulso de rueda: presión + liberación (protocolo RFB clásico). */
    fun onWheel(forward: Boolean, horizontal: Boolean = false) {
        val bit = when {
            horizontal && forward -> 1 shl 5
            horizontal -> 1 shl 6
            forward -> 1 shl 3
            else -> 1 shl 4
        }
        client.sendPointerEvent(bit, lastX, lastY)
        client.sendPointerEvent(0, lastX, lastY)
    }

    private var lastX = 0
    private var lastY = 0

    fun rememberPosition(x: Int, y: Int) {
        lastX = x
        lastY = y
    }
}
