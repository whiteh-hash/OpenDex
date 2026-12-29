// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.vertil.opendex.shell.Session
import java.io.InputStream
import java.io.OutputStream

/**
 * Terminal de la PTY del contenedor (subconjunto VT100 honesto: texto,
 * saltos, backspace, CSI K/J, SGR ignorado). El teclado se captura a nivel de
 * Composable y escribe bytes a la PTY; la salida se lee en un hilo propio.
 */
object TerminalVt {
    const val MAX_LINES = 5_000
    const val MAX_LINE = 4_096

    /** Tope de una secuencia de escape retenida entre chunks (anti-crecimiento). */
    const val MAX_PENDING = 8_192
}

@Composable
fun TerminalScreen(containerId: String, session: Session) {
    var handle: Session.PtyHandle? by remember { mutableStateOf(null) }
    var text by remember { mutableStateOf("") }
    var vtError by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    DisposableEffect(containerId) {
        var reader: Thread? = null
        try {
            val h = session.openPty(containerId, rows = 40, cols = 120)
            handle = h
            val vt = VtParser()
            reader = Thread {
                readLoop(h.input, vt) { rendered -> text = rendered }
            }.apply { isDaemon = true }.also { it.start() }
            focus.requestFocus()
        } catch (e: Exception) {
            vtError = e.message
        }
        onDispose {
            reader?.interrupt()
            session.closePty()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onKeyEvent { event ->
                val h = handle ?: return@onKeyEvent false
                val bytes = keyEventToBytes(event.nativeKeyEvent)
                if (bytes == null) {
                    false
                } else {
                    writeBytes(h.output, bytes)
                    true
                }
            }
            .focusRequester(focus)
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        if (vtError != null) {
            Text("Terminal no disponible: $vtError", fontFamily = FontFamily.Monospace)
        } else {
            Text(text, fontFamily = FontFamily.Monospace)
        }
    }
}

/** Bytes a escribir en la PTY para un KeyEvent (o null si se ignora). */
internal fun keyEventToBytes(e: android.view.KeyEvent?): ByteArray? {
    if (e == null) return null
    if (e.action != android.view.KeyEvent.ACTION_DOWN) return null
    val unicode = e.unicodeChar
    if (unicode != 0) {
        val ch = unicode.toChar()
        if (ch.code in 0x20..0x7E) return byteArrayOf(ch.code.toByte())
    }
    return when (e.keyCode) {
        android.view.KeyEvent.KEYCODE_ENTER,
        android.view.KeyEvent.KEYCODE_NUMPAD_ENTER,
        android.view.KeyEvent.KEYCODE_DPAD_CENTER,
        -> "\r".toByteArray()

        android.view.KeyEvent.KEYCODE_DEL -> byteArrayOf(0x7F)
        android.view.KeyEvent.KEYCODE_TAB -> "\t".toByteArray()
        android.view.KeyEvent.KEYCODE_ESCAPE -> byteArrayOf(0x1B)
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D".toByteArray()
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C".toByteArray()
        android.view.KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A".toByteArray()
        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B".toByteArray()
        else -> null
    }
}

internal fun writeBytes(out: OutputStream, bytes: ByteArray) {
    runCatching {
        out.write(bytes)
        out.flush()
    }
}

/**
 * Parser VT: acumula líneas, interpreta un subconjunto de secuencias y
 * entrega el render completo. No intenta ser xterm; documenta lo que soporta.
 * Las secuencias de escape cortadas por la frontera de un chunk se RETIENEN
 * (pending) y se completan con el siguiente feed().
 */
internal class VtParser {
    private val lines = ArrayDeque<StringBuilder>()
    private var column = 0
    private var pending: String? = null

    init {
        lines.addLast(StringBuilder())
    }

    fun feed(data: String) {
        var s = data
        pending?.let {
            s = it + s
            pending = null
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\n' -> newLine()
                c == '\r' -> column = 0
                c == '\b' -> backspace()
                c == '\u001b' -> {
                    val consumed = parseEscape(s, i)
                    if (consumed < 0) {
                        // Secuencia incompleta: retener para el próximo chunk,
                        // con tope (un stream corrupto no puede crecer pending
                        // sin límite: se descarta y se sigue).
                        val seq = s.substring(i)
                        pending = if (seq.length <= TerminalVt.MAX_PENDING) seq else null
                        return
                    }
                    i += consumed
                }
                else -> putChar(c)
            }
            i++
        }
        trim()
    }

    fun render(): String = lines.joinToString("\n") { it.toString() }

    private fun currentLine(): StringBuilder = lines.last()

    private fun putChar(c: Char) {
        val line = currentLine()
        while (line.length < column) line.append(' ')
        if (line.length >= TerminalVt.MAX_LINE) return
        if (column == line.length) line.append(c) else line[column] = c
        column++
    }

    private fun newLine() {
        lines.addLast(StringBuilder())
        column = 0
    }

    private fun backspace() {
        if (column > 0) column--
    }

    /** Procesa la secuencia que empieza en i ('\u001b'). Devuelve cuántos
     *  caracteres consumir ADEMÁS del propio ESC, o -1 si está incompleta
     *  (el llamador debe retenerla). */
    private fun parseEscape(data: String, i: Int): Int {
        if (i + 1 >= data.length) return -1 // ESC solitario: esperar más
        when (data[i + 1]) {
            '[' -> {
                var j = i + 2
                while (j < data.length && !isFinalByte(data[j])) j++
                if (j >= data.length) return -1 // CSI sin byte final: retener
                val params = data.substring(i + 2, j).filter { it != '?' }
                val n = params.toIntOrNull() ?: 0
                when (data[j]) {
                    'K' -> when (n) { // EL: borrado de línea
                        0 -> { // cursor -> fin
                            val line = currentLine()
                            if (line.length > column) line.setLength(column)
                        }
                        1 -> { // inicio -> cursor
                            val line = currentLine()
                            for (k in 0 until minOf(column, line.length)) line[k] = ' '
                        }
                        else -> { // 2: línea completa
                            currentLine().clear()
                            column = 0
                        }
                    }
                    'J' -> when (n) { // ED: borrado de pantalla
                        0 -> { // cursor -> fin de pantalla (la actual es la última)
                            val line = currentLine()
                            if (line.length > column) line.setLength(column)
                        }
                        else -> { // 2: pantalla completa
                            lines.clear()
                            lines.addLast(StringBuilder())
                            column = 0
                        }
                    }
                    else -> {} // A/B/C/D/H/m y privadas: efecto ignorado
                }
                return j - i
            }
            ']' -> { // OSC: consumir hasta BEL o ESC (ST)
                var j = i + 2
                while (j < data.length && data[j] != '\u0007' && data[j] != '\u001b') j++
                if (j >= data.length) return -1 // OSC sin terminar: retener
                return j - i
            }
            else -> return 1 // ESC + 1 carácter: se descarta
        }
    }

    private fun isFinalByte(c: Char): Boolean =
        (c in 'A'..'Z') || (c in 'a'..'z') || c == '?'

    private fun trim() {
        while (lines.size > TerminalVt.MAX_LINES) lines.removeFirst()
    }
}

/**
 * Divide un buffer en (consumir, retener): si el final corta un carácter
 * UTF-8 multibyte — tenga o no ya bytes de continuación — la cola se retiene
 * para el siguiente bloque.
 */
internal fun utf8Split(bytes: ByteArray): Pair<Int, Int> {
    if (bytes.isEmpty()) return 0 to 0
    // Retroceder sobre bytes de continuación (10xxxxxx), máximo 3.
    var k = bytes.size - 1
    while (k >= 0 && (bytes[k].toInt() and 0xC0) == 0x80 && bytes.size - k <= 4) {
        k--
    }
    if (k >= 0) {
        val lead = bytes[k].toInt() and 0xFF
        val expected = when {
            (lead and 0xF8) == 0xF0 -> 4
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xE0) == 0xC0 -> 2
            else -> 1
        }
        // Incompleto (incluido el caso lead sin continuaciones): retener desde k.
        if (expected > 1 && bytes.size - k < expected) return k to bytes.size - k
    }
    return bytes.size to 0
}

/** Bucle de lectura con decodificación UTF-8 tolerante a cortes de paquete. */
internal fun readLoop(input: InputStream, vt: VtParser, onRender: (String) -> Unit) {
    val pending = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    try {
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            pending.write(buf, 0, n)
            if (pending.size() > 64 * 1024) {
                pending.reset() // anti-crecimiento ante entrada corrupta
                continue
            }
            val bytes = pending.toByteArray()
            val (consume, keep) = utf8Split(bytes)
            if (consume > 0) {
                vt.feed(String(bytes, 0, consume, Charsets.UTF_8))
                onRender(vt.render())
                pending.reset()
                if (keep > 0) pending.write(bytes, consume, keep)
            }
        }
    } catch (_: InterruptedException) {
        // interrupción al salir
    } catch (_: Exception) {
        // EOF o PTY cerrada: DisposableEffect cierra la sesión.
    }
}
