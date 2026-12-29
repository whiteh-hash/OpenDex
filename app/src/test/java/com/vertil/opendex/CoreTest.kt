// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import com.vertil.opendex.container.AptStore
import com.vertil.opendex.container.Launchers
import com.vertil.opendex.container.Snapshots
import com.vertil.opendex.shell.ILinuxSession
import com.vertil.opendex.shell.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Tests unitarios JVM (sin Android runtime; los tipos android.* del AIDL son
 * stubs con returnDefaultValues=true — los fakes nunca invocan su lógica).
 */
class CoreTest {

    // ------------------------------------------------ Session (contrato)

    /**
     * Fake del AIDL: cuenta llamadas y valida el orden. Extiende Binder para
     * que asBinder() devuelva algo real y linkToDeath sea un no-op de stub.
     */
    private class FakeSession : android.os.Binder(), ILinuxSession {
        var connects = 0
        var openPtys = 0
        var connected = false

        override fun asBinder(): android.os.IBinder = this

        override fun connect(clientPackage: String?): Int {
            connects++
            connected = true
            return 1
        }

        override fun openPty(
            containerId: String?, rows: Int, cols: Int,
        ): android.os.ParcelFileDescriptor? {
            if (!connected) throw SecurityException("sin connect()")
            openPtys++
            return null // Session debe propagar el rechazo del servidor
        }

        override fun resizePty(rows: Int, cols: Int) {}
        override fun childStartTime(): Long = 0
        override fun closePty() {}
        override fun run(
            verb: String?, arg1: String?, arg2: String?,
            payload: android.os.ParcelFileDescriptor?,
        ): Int = 0

        override fun exchange(verb: String?, arg1: String?, arg2: String?): String = ""
        override fun readLog(containerId: String?, name: String?, maxBytes: Int): String = ""
        override fun disconnect() {}
        override fun destroy() {}
        override fun connectDiag(): String = ""
    }

    @Test
    fun `session exige connect antes de openPty`() {
        val s = Session.forTesting(FakeSession())
        try {
            s.openPty("demo", 40, 120)
            fail("openPty sin connect() debe lanzar IllegalStateException")
        } catch (e: IllegalStateException) {
            // El mensaje del contrato debe mencionar connect().
            assertTrue(e.message.orEmpty().contains("connect()"))
        }
    }

    @Test
    fun `session ciclo feliz y rechazo del servidor`() {
        val fake = FakeSession()
        val s = Session.forTesting(fake)
        assertEquals(1, s.connect("com.vertil.opendex"))
        // openPty devuelve null en el fake: el servidor "rechazó" la PTY.
        try {
            s.openPty("demo", 40, 120)
            fail("null del servidor debe lanzar IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        assertEquals(1, fake.openPtys)
        assertEquals(Session.State.Connected, s.state)
        s.closePty() // sin PTY abierta: no-op, no lanza
        s.close()
        assertEquals(Session.State.Closed, s.state)
    }

    @Test
    fun `session close es idempotente`() {
        val s = Session.forTesting(FakeSession())
        s.connect("com.vertil.opendex")
        s.close()
        s.close() // segunda llamada: sin efecto ni excepción
        assertEquals(Session.State.Closed, s.state)
    }

    // ------------------------------------------------------- validadores

    @Test
    fun `aptStore valida packageId`() {
        assertTrue(AptStore.isValidPackage("x11-apps"))
        assertTrue(AptStore.isValidPackage("libgtk-3-0"))
        assertFalse(AptStore.isValidPackage("../evil"))
        assertFalse(AptStore.isValidPackage("a b"))
        assertFalse(AptStore.isValidPackage("A_B"))
        assertFalse(AptStore.isValidPackage(""))
        assertFalse(AptStore.isValidPackage("-guion-inicial"))
        assertFalse(AptStore.isValidPackage(".punto-inicial"))
    }

    @Test
    fun `launchers allowlist estricta de binarios`() {
        assertTrue(Launchers.isAllowedBinary("/usr/bin/xterm"))
        assertTrue(Launchers.isAllowedBinary("/bin/ls"))
        assertTrue(Launchers.isAllowedBinary("/usr/local/bin/app"))
        assertTrue(Launchers.isAllowedBinary("/usr/games/supertux"))
        // Los shells de /bin SÍ están en la allowlist de DIRECTORIOS: lanzar
        // /bin/sh desde un .desktop es equivalente a la terminal (que existe
        // por diseño); no cruza ninguna frontera de privilegio.
        assertTrue(Launchers.isAllowedBinary("/bin/sh"))
        assertTrue(Launchers.isAllowedBinary("/bin/bash"))
        // Denegados: rutas de sistema del host, relativos, escapes, fuera de allowlist.
        assertFalse(Launchers.isAllowedBinary("/system/bin/sh"))
        assertFalse(Launchers.isAllowedBinary("/tmp/x"))
        assertFalse(Launchers.isAllowedBinary("xterm"))
        assertFalse(Launchers.isAllowedBinary("/usr/bin/../bin/sh"))
        assertFalse(Launchers.isAllowedBinary("/home/user/evil"))
    }

    @Test
    fun `launchers sanitizeExec exige binario absoluto allowlisted`() {
        assertEquals("/usr/bin/xterm", Launchers.sanitizeExec("/usr/bin/xterm"))
        assertEquals("/usr/bin/xterm", Launchers.sanitizeExec("/usr/bin/xterm -e algo"))
        // El primer token (allowlisted) se queda; los argumentos se descartan.
        assertEquals("/bin/sh", Launchers.sanitizeExec("/bin/sh -c algo"))
        assertNull(Launchers.sanitizeExec("xterm")) // relativo
        assertNull(Launchers.sanitizeExec("%f"))
        assertNull(Launchers.sanitizeExec(""))
        assertNull(Launchers.sanitizeExec("/tmp/payload")) // fuera de allowlist
    }

    @Test
    fun `snapshots guard y nombres`() {
        assertTrue(Snapshots.canSnapshot(containerInUse = false))
        assertFalse(Snapshots.canSnapshot(containerInUse = true))
        assertFalse(Snapshots.canRestore(containerInUse = true))
        assertTrue(Snapshots.isValidName("antes-de-instalar-x"))
        assertFalse(Snapshots.isValidName("../escape"))
        assertFalse(Snapshots.isValidName("con espacios"))
        assertFalse(Snapshots.isValidName(""))
        assertFalse(Snapshots.isValidName("a".repeat(33)))
    }

    @Test
    fun `shell valida rutas opendex`() {
        assertTrue(Shell.isOpendexPath("/data/local/tmp/opendex/c/demo"))
        assertTrue(Shell.isOpendexPath("/data/local/tmp/opendex/dl/root.tar.gz"))
        assertFalse(Shell.isOpendexPath("/data/local/tmp/opendex/../otra"))
        assertFalse(Shell.isOpendexPath("/data/local/tmp/opendex/c/../.."))
        assertFalse(Shell.isOpendexPath("/etc/passwd"))
        assertFalse(Shell.isOpendexPath("data/local/tmp/opendex/x"))
        assertFalse(Shell.isOpendexPath("/data/local/tmp/otra-cosa"))
    }

    @Test
    fun `overlayDisplay filtra solo la spec propia`() {
        val own = OverlayDisplay.OWN_SPEC
        // Añadir preservando ajenas.
        assertEquals(own, OverlayDisplay.addOwnSpec(""))
        assertEquals("1920x1080/420,$own", OverlayDisplay.addOwnSpec("1920x1080/420"))
        assertNull(OverlayDisplay.addOwnSpec(own)) // ya presente: sin cambio
        // Quitar SOLO la propia.
        assertEquals("1920x1080/420", OverlayDisplay.removeOwnSpec("1920x1080/420,$own"))
        assertEquals("", OverlayDisplay.removeOwnSpec(own))
        assertNull(OverlayDisplay.removeOwnSpec("1920x1080/420")) // no estaba
        assertTrue(OverlayDisplay.isOwnSpecPresent("a,$own,b"))
        assertFalse(OverlayDisplay.isOwnSpecPresent("a,b"))
    }

    // -------------------------------------------------------------- RFB

    @Test
    fun `rfb reverseBits8 es involutiva y correcta`() {
        assertEquals(0x80, RfbClient.reverseBits8(0x01))
        assertEquals(0x01, RfbClient.reverseBits8(0x80))
        assertEquals(0x0F, RfbClient.reverseBits8(0xF0))
        assertEquals(0xFF, RfbClient.reverseBits8(0xFF))
        assertEquals(0x00, RfbClient.reverseBits8(0x00))
        // Involutiva sobre un barrido completo.
        var b = 0
        while (b <= 255) {
            assertEquals(b, RfbClient.reverseBits8(RfbClient.reverseBits8(b)))
            b += 7
        }
    }

    @Test
    fun `rfb clave DES de contraseña`() {
        // 'a' = 0x61 = 0110_0001 -> invertido = 1000_0110 = 0x86.
        assertEquals(0x86, RfbClient.reverseBits8('a'.code))
        // La respuesta debe ser de 16 bytes (dos bloques DES).
        val challenge = ByteArray(16) { (it * 3).toByte() }
        val resp = RfbClient.vncAuthResponse("secreto", challenge)
        assertEquals(16, resp.size)
    }

    // ------------------------------------------------------------ Keymap

    @Test
    fun `keymap keysyms basicos`() {
        assertEquals(Keymap.XK_ENTER, Keymap.keysym(66, 0)) // KEYCODE_ENTER
        assertEquals(Keymap.XK_BACKSPACE, Keymap.keysym(67, 0))
        assertEquals(0x61, Keymap.keysym(0, 'a'.code)) // unicode
        assertEquals(0x41, Keymap.keysym(0, 'A'.code))
        assertNull(Keymap.keysym(9999, 0))
    }

    // ------------------------------------------------------ VtParser/UTF8

    @Test
    fun `vtParser texto backspace y overwrite`() {
        val vt = VtParser()
        vt.feed("hola")
        vt.feed("\rmundo")
        assertEquals("mundo", vt.render())
        vt.feed("x\b") // 'x' y backspace: cursor queda sobre la 'x'
        vt.feed("y") // sobrescribe la 'x'
        assertEquals("mundoy", vt.render())
    }

    @Test
    fun `vtParser EL-0 borra de cursor a fin de linea`() {
        val vt = VtParser()
        vt.feed("abcdef")
        vt.feed("\b\b\b") // cursor en col 3
        vt.feed("\u001b[K") // EL 0: cursor -> fin
        assertEquals("abc", vt.render())
    }

    @Test
    fun `vtParser EL-2 limpia la linea`() {
        val vt = VtParser()
        vt.feed("abcdef")
        vt.feed("\u001b[2K")
        assertEquals("", vt.render())
    }

    @Test
    fun `vtParser ED-2 limpia la pantalla`() {
        val vt = VtParser()
        vt.feed("linea1\nlinea2\nlinea3")
        vt.feed("\u001b[2J")
        assertEquals("", vt.render())
    }

    @Test
    fun `vtParser SGR no contamina el render`() {
        val vt = VtParser()
        vt.feed("\u001b[31mrojo\u001b[0m")
        assertEquals("rojo", vt.render())
    }

    @Test
    fun `parsePmPackageLines extrae y deduplica`() {
        val out = "package:com.vertil.opendex\npackage:com.android.shell\nruido\n" +
            "package:com.vertil.opendex\n"
        assertEquals(
            listOf("com.vertil.opendex", "com.android.shell"),
            com.vertil.opendex.shell.parsePmPackageLines(out),
        )
        // OEM sin soporte de --uid: salida de error -> vacío (usa fallback).
        assertTrue(
            com.vertil.opendex.shell.parsePmPackageLines("Error: unknown option --uid").isEmpty(),
        )
    }

    @Test
    fun `parseDumpsysUserIds extrae userIds`() {
        val out = "User 0: userId=10123 installed=true hidden=false\nUser 10: userId=1010123\n"
        assertEquals(
            setOf(10123L, 1010123L),
            com.vertil.opendex.shell.parseDumpsysUserIds(out),
        )
        assertTrue(
            com.vertil.opendex.shell.parseDumpsysUserIds("Unable to find package: x").isEmpty(),
        )
    }

    @Test
    fun `utf8Split retiene multibyte cortado`() {
        // 'é' = 0xC3 0xA9: si llega solo el primer byte, se retiene.
        val cut = byteArrayOf(0x61, 0xC3.toByte())
        val (consume, keep) = utf8Split(cut)
        assertEquals(1, consume)
        assertEquals(1, keep)
        val full = byteArrayOf(0x61, 0xC3.toByte(), 0xA9.toByte())
        val (c2, k2) = utf8Split(full)
        assertEquals(3, c2)
        assertEquals(0, k2)
    }
}
