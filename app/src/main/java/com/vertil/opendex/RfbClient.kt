// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Cliente RFB propio (RFC 6143), implementación original.
 *
 * Alcance del esqueleto: RFB 3.8, autenticación VNCAuth (DES), encodings
 * Raw(0) + CopyRect(1) + pseudo DesktopSize(-223). Fail-closed: si el servidor
 * solo ofrece seguridad "None", se rechaza la conexión.
 *
 * El servidor objetivo (x11vnc) corre en el contenedor, enlazado a 127.0.0.1
 * con contraseña aleatoria de 8 caracteres generada por el servicio.
 */
class RfbClient private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val output: DataOutputStream,
) {

    var frameWidth: Int = 0
        private set
    var frameHeight: Int = 0
        private set

    /** Framebuffer ARGB (un int por píxel, formato android Bitmap). */
    var framebuffer: IntArray = IntArray(0)
        private set

    /** Callback (hilo lector) con el rect actualizado. */
    var onUpdate: ((x: Int, y: Int, w: Int, h: Int) -> Unit)? = null
    var onBell: (() -> Unit)? = null
    var onServerCutText: ((String) -> Unit)? = null

    private var running = false
    private var reader: Thread? = null

    // ----------------------------------------------------------- handshake

    private fun handshake(password: String) {
        // ProtocolVersion: "RFB 003.008\n" (12 bytes).
        val serverVersion = readBytes(12)
        if (!String(serverVersion).startsWith("RFB ")) {
            throw IOException("no es un servidor RFB")
        }
        writeBytes("RFB 003.008\n".toByteArray(Charsets.US_ASCII))

        // Security types (RFB 3.7+).
        val nTypes = input.readUnsignedByte()
        if (nTypes == 0) throw IOException("el servidor rechazó la conexión")
        val types = IntArray(nTypes) { input.readUnsignedByte() }

        val TYPE_VNC_AUTH = 2
        if (TYPE_VNC_AUTH !in types) {
            // Fail-closed: no aceptamos sesión sin autenticación.
            throw IOException("el servidor no ofrece VNC Authentication (tipos: $types)")
        }
        output.writeByte(TYPE_VNC_AUTH)
        output.flush()

        // VNC Authentication (RFC 6143 §7.2.2): challenge DES de 16 bytes.
        val challenge = readBytes(16)
        writeBytes(vncAuthResponse(password, challenge))
        val result = input.readInt()
        if (result != 0) throw IOException("autenticación VNC rechazada (código $result)")

        // ClientInit / ServerInit.
        output.writeByte(1) // shared
        output.flush()
        frameWidth = input.readUnsignedShort()
        frameHeight = input.readUnsignedShort()
        input.readFully(ByteArray(16)) // pixel format del servidor (lo sustituimos)
        val nameLen = input.readInt()
        if (nameLen < 0 || nameLen > 4096) throw IOException("nombre de servidor inválido")
        readBytes(nameLen) // nombre (se descarta)

        framebuffer = IntArray(frameWidth * frameHeight)

        // SetPixelFormat: pedimos 32bpp truecolor little-endian RGB.
        val pf = ByteArray(20)
        pf[0] = 0 // SetPixelFormat
        // pf[1..3] padding
        pf[4] = 32 // bits-per-pixel
        pf[5] = 24 // depth
        pf[6] = 0 // big-endian = false (LSB first)
        pf[7] = 1 // true-color
        setU16(pf, 8, 255); setU16(pf, 10, 255); setU16(pf, 12, 255) // max
        pf[14] = 16; pf[15] = 8; pf[16] = 0 // shifts r/g/b
        writeBytes(pf)

        // SetEncodings (RFC 6143 §7.4.3): [type][pad 3][count u16 en offset 4]
        // [encodings i32 desde offset 6] => 6 + 4*N bytes.
        val enc = ByteArray(18)
        enc[0] = 2 // SetEncodings
        setU16(enc, 4, 3)
        setU32(enc, 6, 0)      // Raw
        setU32(enc, 10, 1)     // CopyRect
        setU32(enc, 14, -223)  // DesktopSize (pseudo-encoding)
        writeBytes(enc)
    }

    // -------------------------------------------------------------- bucle

    fun start() {
        check(!running) { "ya arrancado" }
        running = true
        requestFullscreenUpdate()
        reader = Thread {
            try {
                while (running) readServerMessage()
            } catch (_: Exception) {
                // cierre del socket o error de protocolo: termina el lector
            }
        }.apply { isDaemon = true }.also { it.start() }
    }

    fun stop() {
        running = false
        runCatching { socket.close() }
        reader?.join(1_000)
        reader = null
    }

    private fun requestFullscreenUpdate() {
        val req = ByteArray(10)
        req[0] = 3 // FramebufferUpdateRequest
        req[1] = 0 // incremental = false
        setU16(req, 2, 0); setU16(req, 4, 0)
        setU16(req, 6, frameWidth); setU16(req, 8, frameHeight)
        writeBytes(req)
    }

    private fun requestIncrementalUpdate() {
        val req = ByteArray(10)
        req[0] = 3
        req[1] = 1 // incremental
        setU16(req, 2, 0); setU16(req, 4, 0)
        setU16(req, 6, frameWidth); setU16(req, 8, frameHeight)
        writeBytes(req)
    }

    private fun readServerMessage() {
        when (val type = input.readUnsignedByte()) {
            0 -> readFramebufferUpdate()
            1 -> { // SetColourMapEntries: se descarta de forma acotada
                input.readByte() // padding
                input.readUnsignedShort() // first colour (ignorado)
                val n = input.readUnsignedShort()
                if (n > 4096) throw IOException("colour map gigante")
                readBytes(n * 6)
            }
            2 -> onBell?.invoke()
            3 -> { // ServerCutText
                readBytes(3) // padding
                val len = input.readInt()
                if (len < 0 || len > 1_000_000) throw IOException("cut text fuera de rango")
                onServerCutText?.invoke(String(readBytes(len), Charsets.UTF_8))
            }
            else -> throw IOException("mensaje de servidor desconocido: $type")
        }
    }

    private fun readFramebufferUpdate() {
        input.readByte() // padding
        val nRects = input.readUnsignedShort()
        for (i in 0 until nRects) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val w = input.readUnsignedShort()
            val h = input.readUnsignedShort()
            val encoding = input.readInt()
            when {
                encoding == 0 -> readRawRect(x, y, w, h)
                encoding == 1 -> readCopyRect(x, y, w, h)
                encoding == -223 -> { // DesktopSize: el framebuffer cambió
                    framebuffer = IntArray(w * h)
                    frameWidth = w
                    frameHeight = h
                    onUpdate?.invoke(0, 0, w, h)
                }
                else -> throw IOException("encoding no solicitado: $encoding")
            }
        }
        requestIncrementalUpdate()
    }

    private fun readRawRect(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0 || x + w > frameWidth || y + h > frameHeight) {
            throw IOException("rect fuera del framebuffer")
        }
        val rowBytes = w * 4
        val buf = ByteArray(rowBytes)
        for (row in 0 until h) {
            input.readFully(buf)
            val dst = (y + row) * frameWidth + x
            for (col in 0 until w) {
                val b0 = buf[col * 4].toInt() and 0xFF
                val b1 = buf[col * 4 + 1].toInt() and 0xFF
                val b2 = buf[col * 4 + 2].toInt() and 0xFF
                // little-endian + shifts r16/g8/b0 => b2=R, b1=G, b0=B
                framebuffer[dst + col] = (0xFF shl 24) or (b2 shl 16) or (b1 shl 8) or b0
            }
        }
        onUpdate?.invoke(x, y, w, h)
    }

    private fun readCopyRect(x: Int, y: Int, w: Int, h: Int) {
        val srcX = input.readUnsignedShort()
        val srcY = input.readUnsignedShort()
        if (w <= 0 || h <= 0 || x + w > frameWidth || y + h > frameHeight ||
            srcX + w > frameWidth || srcY + h > frameHeight
        ) {
            throw IOException("copyrect fuera del framebuffer")
        }
        // Copia fila a fila hacia atrás si hay solape.
        for (row in 0 until h) {
            val from = (srcY + row) * frameWidth + srcX
            val to = (y + row) * frameWidth + x
            System.arraycopy(framebuffer, from, framebuffer, to, w)
        }
        onUpdate?.invoke(x, y, w, h)
    }

    // ------------------------------------------------------------- input

    /** buttonMask: bit0 izq, bit1 medio, bit2 der, bit3/4 rueda, bit5/6 h-wheel. */
    @Synchronized
    fun sendPointerEvent(buttonMask: Int, x: Int, y: Int) {
        val m = ByteArray(6)
        m[0] = 5 // PointerEvent
        m[1] = buttonMask.toByte()
        setU16(m, 2, x); setU16(m, 4, y)
        writeBytes(m)
    }

    @Synchronized
    fun sendKeyEvent(down: Boolean, keysym: Int) {
        val m = ByteArray(8)
        m[0] = 4 // KeyEvent
        m[1] = (if (down) 1 else 0).toByte()
        setU32(m, 4, keysym)
        writeBytes(m)
    }

    // ------------------------------------------------------------ helpers

    private fun readBytes(n: Int): ByteArray = ByteArray(n).also { input.readFully(it) }

    @Synchronized
    private fun writeBytes(b: ByteArray) {
        output.write(b)
        output.flush()
    }

    private fun setU16(a: ByteArray, off: Int, v: Int) {
        a[off] = ((v ushr 8) and 0xFF).toByte()
        a[off + 1] = (v and 0xFF).toByte()
    }

    private fun setU32(a: ByteArray, off: Int, v: Int) {
        a[off] = ((v ushr 24) and 0xFF).toByte()
        a[off + 1] = ((v ushr 16) and 0xFF).toByte()
        a[off + 2] = ((v ushr 8) and 0xFF).toByte()
        a[off + 3] = (v and 0xFF).toByte()
    }

    companion object {
        /**
         * Respuesta VNC Auth: la contraseña se trunca/rellena a 8 bytes, cada
         * byte se invierte en bits (el DES de VNC usa la clave en orden
         * inverso) y se cifra el challenge de 16 bytes en ECB.
         */
        fun vncAuthResponse(password: String, challenge: ByteArray): ByteArray {
            require(challenge.size == 16) { "challenge debe ser de 16 bytes" }
            val pw = ByteArray(8)
            val raw = password.toByteArray(Charsets.US_ASCII)
            System.arraycopy(raw, 0, pw, 0, minOf(raw.size, 8))
            val key = ByteArray(8) { reverseBits8(pw[it].toInt()).toByte() }
            val cipher = Cipher.getInstance("DES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            return cipher.doFinal(challenge)
        }

        /** Inversión de los 8 bits de un byte (RFC 6143 §7.2.2). */
        fun reverseBits8(b: Int): Int {
            var r = 0
            var x = b and 0xFF
            repeat(8) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            return r
        }

        fun connect(host: String, port: Int, password: String): RfbClient {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), 5_000)
            // Sin soTimeout: un escritorio estático puede pasar minutos sin
            // tráfico y el lector debe seguir vivo. El cierre es por close().
            socket.soTimeout = 0
            val client = RfbClient(
                socket,
                DataInputStream(socket.getInputStream().buffered()),
                DataOutputStream(socket.getOutputStream()),
            )
            try {
                client.handshake(password)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
            return client
        }
    }
}
