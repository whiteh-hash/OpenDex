// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.desktop

import android.os.Handler
import com.vertil.opendex.Shell
import com.vertil.opendex.shell.Session

/**
 * Integraciones del escritorio: sshd del contenedor SOLO en 127.0.0.1
 * (config constante escrita por el servicio; sin contraseña, sin root) con
 * keepAlive que lo re-arranca si cae.
 */
object Integrations {

    private const val CHECK_INTERVAL_MS = 30_000L

    /**
     * Hilo de fondo para el keepAlive: ensure_sshd puede ejecutar
     * ssh-keygen dentro del contenedor (minutos la primera vez); jamás en
     * el hilo principal.
     */
    private val worker = android.os.HandlerThread("opendex-keepalive").apply { start() }
    private val handler = Handler(worker.looper)
    private var runnable: Runnable? = null
    private var activeContainer: String? = null

    /** Arranca sshd y deja el keepAlive programado. */
    fun ensureSshd(session: Session, containerId: String): Int {
        require(Shell.CONTAINER_ID.matches(containerId))
        val rc = session.run("ensure_sshd", containerId)
        startKeepAlive(session, containerId)
        return rc
    }

    fun status(session: Session, containerId: String): String {
        require(Shell.CONTAINER_ID.matches(containerId))
        return session.exchange("sshd_status", containerId)
    }

    private fun startKeepAlive(session: Session, containerId: String) {
        stopKeepAlive()
        activeContainer = containerId
        val r = object : Runnable {
            override fun run() {
                val cid = activeContainer ?: return
                val st = runCatching { status(session, cid) }.getOrDefault("STOPPED")
                if (st != "RUNNING") {
                    runCatching { session.run("ensure_sshd", cid) }
                }
                handler.postDelayed(this, CHECK_INTERVAL_MS)
            }
        }
        runnable = r
        handler.postDelayed(r, CHECK_INTERVAL_MS)
    }

    fun stopKeepAlive() {
        runnable?.let { handler.removeCallbacks(it) }
        runnable = null
        activeContainer = null
    }
}
