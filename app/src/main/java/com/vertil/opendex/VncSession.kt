// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.os.Handler
import android.os.Looper
import com.vertil.opendex.shell.Session

/**
 * Sesión de escritorio por la vía RFB: X11Session (Xvfb loopback-xauth) +
 * x11vnc en 127.0.0.1 con contraseña aleatoria de 8 caracteres + RfbClient.
 *
 * La contraseña NUNCA viaja por argv (passwdfile 0600 en el árbol del
 * servicio) y solo cruza el Binder app<->shell, que no es observable por
 * terceras apps.
 */
class VncSession(private val session: Session) {

    private var x11: X11Session? = null
    var client: RfbClient? = null
        private set

    var onFrame: ((x: Int, y: Int, w: Int, h: Int) -> Unit)? = null
    var onBell: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    /** Arranca Xvfb + x11vnc y conecta el cliente RFB. */
    fun start(containerId: String) {
        check(client == null) { "VncSession ya arrancada" }
        val x = X11Session(session)
        x.start(containerId)
        x11 = x

        val res = session.exchange("start_vnc", containerId, x.display.toString())
        require(res != "FAIL") {
            "x11vnc no arrancó · " +
                runCatching { session.diag() }.getOrDefault("").take(200)
        }
        val (port, password) = res.split('|', limit = 2)
        // OJO: el mensaje NUNCA incluye $res (contiene la contraseña VNC).
        val p = port.toIntOrNull() ?: throw IllegalStateException(
            "puerto VNC inválido · " +
                runCatching { session.diag() }.getOrDefault("").take(200),
        )

        val c = RfbClient.connect("127.0.0.1", p, password)
        c.onUpdate = { x0, y0, w, h -> main.post { onFrame?.invoke(x0, y0, w, h) } }
        c.onBell = { main.post { onBell?.invoke() } }
        c.start()
        client = c
    }

    fun stop(containerId: String) {
        client?.stop()
        client = null
        x11?.stop(containerId)
        x11 = null
    }
}
