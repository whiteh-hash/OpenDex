// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Constantes de rutas del árbol shell y estado del permiso Shizuku.
 *
 * IMPORTANTE (diseño tras el hallazgo de compilación R5): Shizuku.newProcess
 * es PRIVADO en la API pública — la vía pública para ejecutar comandos con
 * uid shell es el UserService. Por eso la app NO ejecuta comandos
 * directamente: TODA operación con privilegio pasa por verbos allowlisted
 * de ILinuxSession (uid-gate + validación por verbo en el servidor).
 * Una sola ruta de privilegio, auditable.
 */
object Shell {

    const val OPENDEX_BASE = "/data/local/tmp/opendex"
    const val CONTAINERS_DIR = "$OPENDEX_BASE/c"
    const val DOWNLOADS_DIR = "$OPENDEX_BASE/dl"
    const val SESSIONS_DIR = "$OPENDEX_BASE/s"
    const val BIN_DIR = "$OPENDEX_BASE/bin"
    const val LIB_DIR = "$OPENDEX_BASE/lib"
    const val TMP_DIR = "$OPENDEX_BASE/tmp"
    const val PROOT = "$BIN_DIR/proot"
    const val PRELOAD_LIB = "$LIB_DIR/libopendex_preload.so"

    /** id de contenedor: minúsculas+dígitos, 1..16 (sin puntos ni barras). */
    val CONTAINER_ID: Regex = Regex("^[a-z0-9]{1,16}$")

    /** ¿Puede la app leer este path? Solo rutas dentro de OPENDEX_BASE. */
    fun isOpendexPath(p: String): Boolean {
        if (!p.startsWith("$OPENDEX_BASE/")) return false
        if (p.length > 4096) return false
        if ('\n' in p || '\u0000' in p) return false
        val rel = p.removePrefix("$OPENDEX_BASE/")
        return rel.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    // ------------------------------------------------------------ Shizuku

    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    fun isAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Exception) {
        false
    }

    fun requestPermission(requestCode: Int) {
        Shizuku.requestPermission(requestCode)
    }
}
