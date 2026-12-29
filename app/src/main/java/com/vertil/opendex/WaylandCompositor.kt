// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import java.security.SecureRandom

/**
 * Enlace Kotlin al compositor Wayland de Rust (fase 3, esqueleto).
 *
 * Propiedades de seguridad del lado nativo (rust/src/lib.rs):
 *  - Socket de RUTA con nombre aleatorio de 128 bits (SecureRandom aquí,
 *    pasada al native) y directorio padre 0700.
 *  - Verificación SO_PEERCRED por conexión + allowlist de uids.
 *  - Sin sockets abstractos (el shim LD_PRELOAD los prohíbe en el contenedor).
 *
 * Fail-closed: si la librería nativa no está disponible (fase de verificación
 * pendiente), start() devuelve false y la característica queda DESACTIVADA;
 * jamás hay fallback a un socket sin autenticar.
 */
object WaylandCompositor {

    private var started = false
    private var socketPath: String? = null

    /** Nombre de socket aleatorio de 128 bits (32 hex). */
    fun randomSocketName(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Arranca el compositor nativo en la ruta dada (dir padre 0700). */
    fun start(path: String, allowUids: IntArray): Boolean {
        check(!started) { "compositor ya arrancado" }
        return try {
            System.loadLibrary("opendex_compositor")
            val rc = nativeStart(path, allowUids)
            if (rc == 0) {
                started = true
                socketPath = path
                true
            } else {
                false
            }
        } catch (_: UnsatisfiedLinkError) {
            // Fase 3: la librería se construye con cargo; si no está, off.
            false
        }
    }

    fun stop() {
        if (started) {
            nativeStop()
            started = false
            socketPath = null
        }
    }

    fun isRunning(): Boolean = started

    fun currentSocketPath(): String? = socketPath

    private external fun nativeStart(socketPath: String, allowUids: IntArray): Int
    private external fun nativeStop()
}
