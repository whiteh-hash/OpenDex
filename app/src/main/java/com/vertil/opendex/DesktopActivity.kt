// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import com.vertil.opendex.shell.Session

/**
 * Frame con contador: Compose compara por igualdad estructural y Bitmap
 * no redefine equals; sin el tick, actualizar el mismo objeto no
 * recompondría.
 */
private data class FrameRef(val bmp: Bitmap, val tick: Long)

/**
 * Escritorio remoto: framebuffer RFB dibujado en Compose + entrada completa
 * (puntero con drag, teclado).
 *
 * - El arranque (binder bloqueantes de ~2-12 s + socket RFB) corre en un
 *   hilo de fondo: nada de red ni binder pesado en main (NetworkOnMainThread
 *   está prohibido por la plataforma).
 * - Ciclo de vida con try/finally (prohibición §4): TODA la limpieza de
 *   overlay/VNC/X11 ocurre en el finally del onDestroy.
 */
class DesktopActivity : ComponentActivity() {

    private var vnc: VncSession? = null
    private var routing: InputRouting? = null
    private var startThread: Thread? = null

    /** Evita que el hilo de arranque asigne estado tras un onDestroy. */
    @Volatile
    private var destroyed = false

    private val containerId: String? by lazy { intent.getStringExtra("container") }
    private val useOverlay: Boolean by lazy { intent.getBooleanExtra("overlay", false) }

    private val frame = mutableStateOf<FrameRef?>(null)
    private val tick = java.util.concurrent.atomic.AtomicLong()
    private val status = mutableStateOf("iniciando")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DesktopScreen(
                frame = frame.value,
                status = status.value,
                routing = routing,
            )
        }
        // El intent es interno (exported=false): solo el extra "container"
        // validado; cualquier otro contenido del intent se ignora.
        val cid = containerId?.takeIf { ContainerManager.isValidId(it) }
        if (cid == null) {
            status.value = "falta contenedor válido"
            return
        }
        startThread = Thread { startDesktop(cid) }.also { it.start() }
    }

    private fun startDesktop(cid: String) {
        val s = MainActivity.session
        if (s == null || (s.state != Session.State.Connected && s.state != Session.State.PtyOpen)) {
            status.value = "sesión no disponible"
            return
        }
        try {
            if (useOverlay) OverlayDisplay.enable(s)
            val v = VncSession(s)
            v.onFrame = { x, y, w, h -> renderRect(v, x, y, w, h) }
            v.start(cid)
            if (destroyed) {
                // La activity murió durante el arranque: limpiar y salir.
                runCatching { v.stop(cid) }
                runCatching { if (useOverlay) OverlayDisplay.disable(s) }
                return
            }
            vnc = v
            routing = InputRouting(v.client!!)
            renderRect(v, 0, 0, v.client!!.frameWidth, v.client!!.frameHeight)
            status.value = "conectado"
        } catch (e: Exception) {
            status.value = "error: ${e.message}"
            // Limpieza inmediata del estado a medias (la definitiva, en onDestroy):
            // si Xvfb arrancó pero x11vnc/RFB falló, paramos el display completo.
            runCatching { vnc?.stop(cid) ?: s.run("stop_display", cid) }
            vnc = null
            routing = null
            runCatching { if (useOverlay) OverlayDisplay.disable(s) }
        }
    }

    /** Copia al Bitmap SOLO el rect notificado y publica un FrameRef nuevo. */
    private fun renderRect(v: VncSession, x: Int, y: Int, w: Int, h: Int) {
        val c = v.client ?: return
        val fw = c.frameWidth
        val fh = c.frameHeight
        if (fw <= 0 || fh <= 0 || w <= 0 || h <= 0) return
        val bmp = frame.value?.bmp?.takeIf { it.width == fw && it.height == fh }
            ?: Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888)
        val rx = x.coerceIn(0, fw - 1)
        val ry = y.coerceIn(0, fh - 1)
        val rw = (w - (rx - x)).coerceAtMost(fw - rx)
        val rh = (h - (ry - y)).coerceAtMost(fh - ry)
        if (rw <= 0 || rh <= 0) return
        val region = IntArray(rw * rh)
        var i = 0
        for (row in 0 until rh) {
            val from = (ry + row) * fw + rx
            System.arraycopy(c.framebuffer, from, region, i, rw)
            i += rw
        }
        bmp.setPixels(region, 0, rw, rx, ry, rw, rh)
        frame.value = FrameRef(bmp, tick.incrementAndGet())
    }

    /** Teclado a nivel de Activity: captura antes que Compose. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val r = routing
        if (r != null && r.onKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        routing?.releaseAll() // sin teclas pegadas al perder foco
    }

    override fun onDestroy() {
        destroyed = true
        try {
            startThread?.join(2_000)
            routing?.releaseAll()
            val cid = containerId?.takeIf { ContainerManager.isValidId(it) }
            if (cid != null) vnc?.stop(cid)
            if (useOverlay) {
                // La limpieza del overlay hace binder+exec vía UserService:
                // en hilo de fondo para no bloquear el hilo main durante la
                // destrucción (trade-off documentado: si el proceso muriera
                // al instante, el entry quedaría — mitigado con el guard de
                // solo-nuestra-spec en el próximo arranque).
                val s = MainActivity.session
                if (s != null) {
                    Thread {
                        runCatching { OverlayDisplay.disable(s) }
                    }.apply { isDaemon = true }.start()
                }
            }
        } finally {
            routing = null
            vnc = null
            startThread = null
            super.onDestroy()
        }
    }
}

@androidx.compose.runtime.Composable
private fun DesktopScreen(
    frame: FrameRef?,
    status: String,
    routing: InputRouting?,
) {
    // Estado estable: pointerInput se keya SOLO por routing (estable). Si se
    // keyara por el FrameRef, la corrutina de gestos se cancelaría en cada
    // rect RFB y el estado pressed se perdería (botón remoto pegado).
    val currentFrame = androidx.compose.runtime.rememberUpdatedState(frame)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(routing) {
                if (routing == null) return@pointerInput
                awaitEachGesture {
                    var pressed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        val f = currentFrame.value
                        val nowPressed = change.pressed
                        if (f != null && (nowPressed || pressed)) {
                            // `size` es el tamaño del área de puntero del scope.
                            val sx = f.bmp.width.toFloat() / size.width.coerceAtLeast(1)
                            val sy = f.bmp.height.toFloat() / size.height.coerceAtLeast(1)
                            val fx = (change.position.x * sx).toInt()
                                .coerceIn(0, f.bmp.width - 1)
                            val fy = (change.position.y * sy).toInt()
                                .coerceIn(0, f.bmp.height - 1)
                            routing.rememberPosition(fx, fy)
                            routing.onPointer(if (nowPressed) 1 else 0, fx, fy)
                        }
                        pressed = nowPressed
                        if (!nowPressed && event.changes.all { !it.pressed }) break
                    }
                    // Defensa: si el gesto termina con botones aún "abajo",
                    // liberar para no dejar nada pegado en el escritorio.
                    if (pressed) {
                        routing.releaseAll()
                    }
                }
            },
    ) {
        if (frame != null) {
            Image(
                bitmap = frame.bmp.asImageBitmap(),
                contentDescription = "escritorio",
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text("OpenDex — $status")
        }
    }
}
