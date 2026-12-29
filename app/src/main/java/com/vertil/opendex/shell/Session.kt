// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sesión cliente del UserService. CONTRATO (exigido aquí y en el servidor):
 *
 *   connect() DEBE llamarse antes de openPty().
 *
 * El estado es una máquina que rechaza cualquier uso fuera de orden con
 * IllegalStateException explícita. El servidor verifica además el uid en cada
 * llamada, así que un cliente fuera de contrato no gana nada.
 *
 * La vinculación con Shizuku es bindUserService: el binder se entrega solo a
 * esta app y se desvincula al cerrar (o cuando Shizuku detecta la muerte del
 * proceso, destruyendo el servicio y su PTY vía destroy() del AIDL).
 */
class Session private constructor(
    @Volatile private var binder: ILinuxSession?,
    private val onBinderDeath: () -> Unit,
) {

    sealed class State {
        object Disconnected : State()
        object Connected : State()
        object PtyOpen : State()
        object Closed : State()
    }

    @Volatile
    var state: State = State.Disconnected
        private set

    private val closed = AtomicBoolean(false)
    private var deathRecipient: IBinder.DeathRecipient? = null

    /** PTY abierta; creada SOLO vía Session.openPty. */
    inner class PtyHandle(val pfd: ParcelFileDescriptor) {
        /**
         * NOTA (deuda heredada §3 resuelta por diseño): en Android,
         * FileInputStream/FileOutputStream sobre un fd ajeno NO es dueño del
         * fd (isFdOwner=false), y .use{} lo cerraría prematuramente. Aquí NO
         * se usa .use{} sobre estos streams: se crean una vez y el CIERRE
         * ÚNICO lo hace Session.close()/closePty() sobre el pfd, protegido
         * por AtomicBoolean.
         */
        val input: InputStream by lazy { FileInputStream(pfd.fileDescriptor) }
        val output: OutputStream by lazy { FileOutputStream(pfd.fileDescriptor) }
    }

    private var pty: PtyHandle? = null

    // ------------------------------------------------------------ máquina

    @Synchronized
    fun connect(clientPackage: String): Int {
        checkState(State.Disconnected, "connect")
        val b = binderOrNull()
        val version = b.connect(clientPackage)
        require(version >= 1) { "versión de protocolo incompatible: $version" }
        watchDeath(b)
        state = State.Connected
        return version
    }

    /** Diagnóstico del último fallo del servidor para ESTE cliente. */
    @Synchronized
    fun diag(): String = binderOrNull().diag()

    @Synchronized
    fun openPty(containerId: String, rows: Int, cols: Int): PtyHandle {
        // El contrato del proyecto: connect() antes de openPty().
        checkState(State.Connected, "openPty")
        val pfd = binderOrNull().openPty(containerId, rows, cols)
            ?: throw IllegalStateException(
                binderOrNull().diag().ifBlank { "el servidor rechazó la PTY" },
            )
        val handle = PtyHandle(pfd)
        pty = handle
        state = State.PtyOpen
        return handle
    }

    @Synchronized
    fun resize(rows: Int, cols: Int) {
        checkState(State.PtyOpen, "resize")
        binderOrNull().resizePty(rows, cols)
    }

    @Synchronized
    fun childStartTime(): Long {
        checkState(State.PtyOpen, "childStartTime")
        return binderOrNull().childStartTime()
    }

    @Synchronized
    fun run(
        verb: String, arg1: String? = null, arg2: String? = null,
        payload: ParcelFileDescriptor? = null,
    ): Int {
        checkStateAny(setOf(State.Connected, State.PtyOpen), "run")
        return binderOrNull().run(verb, arg1, arg2, payload)
    }

    @Synchronized
    fun exchange(verb: String, arg1: String? = null, arg2: String? = null): String {
        checkStateAny(setOf(State.Connected, State.PtyOpen), "exchange")
        return binderOrNull().exchange(verb, arg1, arg2)
    }

    @Synchronized
    fun readLog(containerId: String, name: String, maxBytes: Int): String {
        checkStateAny(setOf(State.Connected, State.PtyOpen), "readLog")
        return binderOrNull().readLog(containerId, name, maxBytes)
    }

    @Synchronized
    fun closePty() {
        if (state != State.PtyOpen) return
        // Primero el cierre local (siempre posible), luego el remoto.
        pty?.pfd?.runCatching { close() }
        pty = null
        runCatching { binderOrNull().closePty() }
        if (state == State.PtyOpen) state = State.Connected
    }

    /** Cierre total idempotente: PTY + binder + unbind del UserService. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(this) {
            pty?.pfd?.runCatching { close() }
            pty = null
            deathRecipient?.let { dr ->
                binder?.asBinder()?.runCatching { unlinkToDeath(dr, 0) }
            }
            runCatching { binder?.disconnect() }
        }
        runCatching { unbind() }
        state = State.Closed
    }

    // ----------------------------------------------------------- helpers

    private fun binderOrNull(): ILinuxSession =
        binder ?: throw IllegalStateException("binder no disponible (aún conectando)")

    private fun checkState(expected: State, op: String) {
        check(state == expected) {
            "$op() requiere estado ${expected::class.simpleName} " +
                "(actual: ${state::class.simpleName}); ¿se llamó connect() antes de openPty()?"
        }
    }

    private fun checkStateAny(expected: Set<State>, op: String) {
        check(state in expected) { "$op() fuera de estado: ${state::class.simpleName}" }
    }

    private fun watchDeath(b: ILinuxSession) {
        val recipient = IBinder.DeathRecipient {
            binder = null
            state = State.Closed
            onBinderDeath()
        }
        b.asBinder().linkToDeath(recipient, 0)
        deathRecipient = recipient
    }

    // ------------------------------------------------- binding (Shizuku)

    private var args: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null

    private fun unbind() {
        val a = args ?: return
        val c = connection ?: return
        runCatching { Shizuku.unbindUserService(a, c, true) }
    }

    companion object {
        /**
         * Vincula el UserService con Shizuku (API pública: Shizuku.UserServiceArgs).
         * Devuelve la Session en estado Disconnected; hay que llamar connect()
         * cuando onConnected dispare.
         */
        fun bind(
            context: Context,
            onConnected: () -> Unit,
            onBinderDeath: () -> Unit,
        ): Session {
            val componentName = ComponentName(
                "com.vertil.opendex", LinuxSessionService::class.java.name,
            )
            val request = Shizuku.UserServiceArgs(componentName)
                .daemon(false)
                .processNameSuffix("opendex_session")
                .version(1)

            val session = Session(null, onBinderDeath)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    session.binder = service?.let { ILinuxSession.Stub.asInterface(it) }
                    onConnected()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    session.binder = null
                    session.state = State.Closed
                    onBinderDeath()
                }
            }
            Shizuku.bindUserService(request, connection)
            session.args = request
            session.connection = connection
            return session
        }

        /** Constructor para tests: inyecta un binder falso. */
        fun forTesting(binder: ILinuxSession, onBinderDeath: () -> Unit = {}): Session =
            Session(binder, onBinderDeath)
    }
}
