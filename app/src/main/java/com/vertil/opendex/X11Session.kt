// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import com.vertil.opendex.shell.Session

/**
 * Sesión X11 del contenedor: reserva de display, cookie xauth de 128 bits
 * (generada por el servicio) y Xvfb con -nolisten tcp (SOLO socket unix).
 *
 * El servidor X nunca escucha TCP: la única vía de entrada es el socket
 * /tmp/.X11-unix/X<N> del contenedor, protegido por xauth.
 */
class X11Session(private val session: Session) {

    var display: Int = -1
        private set

    /** Reserva display y arranca Xvfb. Devuelve el número de display. */
    fun start(containerId: String): Int {
        require(display < 0) { "X11Session ya arrancada" }
        val d = session.exchange("alloc_display", containerId)
        require(d != "NONE") { "sin displays libres" }
        val n = d.toIntOrNull() ?: throw IllegalStateException("display inválido: $d")
        val res = session.exchange("start_xvfb", containerId, n.toString())
        require(res == "OK") {
            "Xvfb no arrancó: $res · " +
                runCatching { session.diag() }.getOrDefault("").take(200)
        }
        display = n
        return n
    }

    /** Detiene Xvfb (el servicio mata por pidfile). */
    fun stop(containerId: String) {
        if (display < 0) return
        session.run("stop_display", containerId)
        display = -1
    }
}
