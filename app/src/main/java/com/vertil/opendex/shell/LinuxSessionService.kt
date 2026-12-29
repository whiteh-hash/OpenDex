// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.shell

import android.os.Binder
import android.os.ParcelFileDescriptor
import com.vertil.opendex.Shell
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * UserService de OpenDex: corre como uid shell (2000) en un proceso aparte,
 * instanciado por Shizuku desde este APK (constructor SIN argumentos).
 *
 * MODELO DE SEGURIDAD (ver ARQUITECTURA.md):
 *  1. Shizuku solo entrega el binder a la app solicitante (vía ShizukuProvider).
 *  2. Defensa en profundidad: [connect] fija el uid llamante tras verificar
 *     que clientPackage pertenece a ese uid (`pm list packages --uid`).
 *     TODOS los demás métodos exigen ese uid exacto (lección del RuntimeBinder
 *     sin uid-check de la auditoría del género).
 *  3. No existe ejecución arbitraria: run()/exchange() son allowlists de
 *     verbos; cada verbo construye argv con constantes + argumentos validados
 *     por regex/allowlist. ProcessBuilder con argv array: jamás `sh -c`.
 *  4. proot se ejecuta como binario separado (nunca se enlaza, GPL-2.0+).
 *  5. El shim libopendex_preload.so es un CONTROL DE SEGURIDAD: si falta,
 *     openPty falla (fail-closed), no se arranca el contenedor sin él.
 *
 * ROBUSTEZ BINDER: ninguna excepción escapa jamás de un método AIDL (una
 * excepción no capturada MATA el proceso del servicio). Cada override
 * devuelve el error por contrato: null / negativo / "ERR".
 *
 * Ciclo de vida: Shizuku llama a destroy() (código 16777114 del AIDL) al
 * destruir el UserService; ahí se cierra la PTY. Sin onDestroy() de lib.
 */
class LinuxSessionService(private val context: android.content.Context?) : ILinuxSession.Stub() {

    /** Fallback sin Context (tests). Shizuku prefiere el constructor (Context). */
    constructor() : this(null)

    companion object {
        const val PROTOCOL_VERSION = 1

        /**
         * Paquetes del bootstrap. MANTENER SINCRONIZADO con
         * scripts/bootstrap_ubuntu.sh (ruta de desarrollo/manual).
         */
        const val BOOTSTRAP_PACKAGES =
            "x11vnc xvfb openbox xterm xauth openssh-server procps less vim-tiny locales"

        /** Config de sshd embebida: SOLO loopback, sin contraseña, sin root. */
        private val SSHD_CONFIG = """
            Port 2222
            ListenAddress 127.0.0.1
            PasswordAuthentication no
            PermitRootLogin no
            AllowTcpForwarding no
            X11Forwarding no
            UsePAM no
        """.trimIndent()

        private val FILE_NAME: Regex = Regex("^[A-Za-z0-9._-]{1,128}$")
        private val SHA256_HEX: Regex = Regex("^[a-f0-9]{64}$")
        private val PACKAGE_ID: Regex = Regex("^[a-z0-9][a-z0-9+.\\-]{0,199}$")
        private val SNAPSHOT_NAME: Regex = Regex("^[a-z0-9_-]{1,32}$")
        private val DESKTOP_ID: Regex = Regex("^[a-zA-Z0-9._-]{1,64}$")
        private val DISPLAY_NUM: Regex = Regex("^\\d{1,2}$")
        private val ALLOWED_BINARIES: Regex =
            Regex("^/(usr/)?(bin|local/bin|games)/[a-z0-9._+-]{1,64}$")
        private val ALLOWED_LOGS = setOf("apt.log", "boot.log", "vnc.log", "sshd.log", "snap.log")

        /** Entradas de overlay_display_devices: 1600x900/280 (,separadas). */
        private val OVERLAY_SPECS: Regex =
            Regex("^(\\d{2,4}x\\d{2,4}/\\d{2,3})(,\\d{2,4}x\\d{2,4}/\\d{2,3})*$")
        private const val VNC_ALPHABET =
            "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val BASE_PATH = "/data/local/tmp/opendex"

        /** Binarios del HOST por ruta absoluta: el proceso UserService puede
         *  tener un PATH mínimo; jamás dependemos de él (lección R6). */
        private const val PM = "/system/bin/pm"
        private const val DUMPSYS = "/system/bin/dumpsys"
        private const val SETTINGS = "/system/bin/settings"
        private const val TAR = "/system/bin/tar"
        private const val SETSID = "/system/bin/setsid"

        /** Id de paquete cliente plausible (applicationId Android). */
        private val CLIENT_PACKAGE_ID: Regex = Regex("^[a-zA-Z][a-zA-Z0-9._]{0,200}$")

        /** Ruta del shim DENTRO del guest (bind-mount de proot). */
        private const val GUEST_PRELOAD = "/libopendex_preload.so"

        /** Directorio de sesión VISTO POR EL GUEST (proot lo traduce). */
        private const val GUEST_SESSION_DIR = "/tmp/.opendex-s"

        /** Tag del shim copiado: al cambiar, se recopia (limpia versiones viejas). */
        private const val PRELOAD_TAG = "v2-glibc"

        init {
            System.loadLibrary("opendex_pty")
        }
    }

    // natives de pty.c (static native -> jclass en JNI)
    private external fun ptySpawn(
        argv: Array<String>, envp: Array<String>, rows: Int, cols: Int,
    ): IntArray?
    private external fun ptyResize(fd: Int, rows: Int, cols: Int): Boolean
    private external fun ptyWait(pid: Int): Int
    private external fun ptyStartTime(pid: Int): Long

    // ------------------------------------------------------------- estado

    /** Cliente fijado en connect(); único uid autorizado en el resto. */
    private var pinnedUid: Int = -1

    /** PTY abierta. El master queda en el servicio (resize/cierre ordenado). */
    private var masterPfd: ParcelFileDescriptor? = null
    private var childPid: Int = -1
    private var childStart: Long = 0
    private var ptyContainer: String? = null
    private val lock = Any()

    /** Diagnóstico del último connect() POR uid (cada cliente ve solo el suyo). */
    private val diags = mutableMapOf<Int, String>()

    private fun recordDiag(text: String) {
        synchronized(diags) { diags[Binder.getCallingUid()] = text.take(500) }
    }

    private fun diagOf(uid: Int): String = synchronized(diags) { diags[uid].orEmpty() }

    // ----------------------------------------------------------- uid-gate

    private fun enforce() {
        val uid = Binder.getCallingUid()
        synchronized(lock) {
            if (pinnedUid != uid) {
                throw SecurityException("cliente no registrado (connect() primero)")
            }
        }
    }

    private fun base(): File = File(BASE_PATH)
    private fun containerDir(id: String) = File(base(), "c/$id")
    private fun sessionDir(id: String) = File(base(), "s/$id")

    // --------------------------------------------------------------- AIDL
    // Ninguna excepción cruza el binder: errores por contrato.

    override fun connect(clientPackage: String?): Int = try {
        connectImpl(clientPackage)
    } catch (e: Exception) {
        recordDiag("connect threw ${e.javaClass.simpleName}: ${e.message?.take(160)}")
        -2
    }

    /** Diagnóstico del último fallo del uid llamante (solo ve el suyo). */
    override fun diag(): String = try {
        diagOf(Binder.getCallingUid())
    } catch (_: Exception) {
        ""
    }

    override fun openPty(
        containerId: String?, rows: Int, cols: Int,
    ): ParcelFileDescriptor? = try {
        enforce()
        openPtyImpl(containerId, rows, cols)
    } catch (e: Exception) {
        recordDiag("openPty ${e.javaClass.simpleName}: ${e.message?.take(220)}")
        null
    }

    override fun resizePty(rows: Int, cols: Int) {
        try {
            enforce()
            resizePtyImpl(rows, cols)
        } catch (_: Exception) {
        }
    }

    override fun childStartTime(): Long = try {
        enforce()
        synchronized(lock) { childStart }
    } catch (_: Exception) {
        0L
    }

    override fun closePty() {
        try {
            enforce()
            closePtyLocked()
        } catch (_: Exception) {
        }
    }

    override fun run(
        verb: String?, arg1: String?, arg2: String?, payload: ParcelFileDescriptor?,
    ): Int = try {
        enforce()
        runImpl(verb, arg1, arg2, payload)
    } catch (e: Exception) {
        recordDiag("run($verb) ${e.javaClass.simpleName}: ${e.message?.take(220)}")
        -1
    }

    override fun exchange(verb: String?, arg1: String?, arg2: String?): String = try {
        enforce()
        exchangeImpl(verb, arg1, arg2)
    } catch (e: Exception) {
        recordDiag("exchange($verb) ${e.javaClass.simpleName}: ${e.message?.take(220)}")
        "ERR"
    }

    override fun readLog(containerId: String?, name: String?, maxBytes: Int): String = try {
        enforce()
        readLogImpl(containerId, name, maxBytes)
    } catch (_: Exception) {
        ""
    }

    override fun disconnect() {
        try {
            enforce()
            closePtyLocked()
            synchronized(lock) { pinnedUid = -1 }
        } catch (_: Exception) {
        }
    }

    /** Llamado por el SERVIDOR Shizuku al destruir el UserService:
     *  sin enforce() (el llamante no es el cliente). Solo limpieza. */
    override fun destroy() {
        closePtyLocked()
    }

    // ------------------------------------------------------ implementación

    private fun connectImpl(clientPackage: String?): Int {
        if (clientPackage == null || !CLIENT_PACKAGE_ID.matches(clientPackage)) {
            recordDiag("clientPackage inválido")
            return -1
        }
        val uid = Binder.getCallingUid()
        // Vía PRINCIPAL: PackageManager con el Context que Shizuku entrega al
        // UserService. API de plataforma: sin shell, sin PATH, sin formatos OEM.
        val ctx = context
        if (ctx != null) {
            val pkgs = runCatching {
                ctx.packageManager.getPackagesForUid(uid)
            }.getOrNull()
            if (pkgs != null) {
                val ok = pkgs.contains(clientPackage)
                recordDiag(
                    "uid=$uid vía PackageManager: " +
                        "[${pkgs.take(3).joinToString(",")}] match=$ok",
                )
                if (!ok) return -1
                return pin(uid)
            }
            recordDiag("uid=$uid PackageManager=null; cayendo a estrategia shell")
        }
        // Fallback sin Context (tests): doble estrategia shell (fail-closed):
        //  A) pm list packages --uid N  (formato package:<nombre>)
        //  B) dumpsys package <pkg>     (formato userId=<n>)
        val pmOut = runCatching {
            shCapture(listOf(PM, "list", "packages", "--uid", uid.toString()))
        }.getOrDefault("")
        val pkgs = parsePmPackageLines(pmOut)
        if (pkgs.isNotEmpty()) {
            val ok = pkgs.contains(clientPackage)
            recordDiag(
                "uid=$uid vía pm: ${pkgs.size} paquete(s) " +
                    "[${pkgs.take(3).joinToString(",")}] match=$ok " +
                    "PATH=${System.getenv("PATH") ?: "<sin PATH>"}",
            )
            if (!ok) return -1
        } else {
            val dOut = runCatching {
                shCapture(listOf(DUMPSYS, "package", clientPackage))
            }.getOrDefault("")
            val uids = parseDumpsysUserIds(dOut)
            recordDiag(
                "uid=$uid vía dumpsys: userIds=[${uids.joinToString(",")}] " +
                    "PATH=${System.getenv("PATH") ?: "<sin PATH>"} " +
                    "pmOut=${pmOut.take(80).replace('\n', ' ')}",
            )
            if (uids.isEmpty()) return -1 // paquete desconocido: nada verificable
            if (!uids.contains(uid.toLong())) return -1
        }
        return pin(uid)
    }

    private fun pin(uid: Int): Int {
        synchronized(lock) {
            if (pinnedUid != -1 && pinnedUid != uid) return -3 // sesión fijada a otro uid
            pinnedUid = uid
        }
        ensureRuntimeDirs()
        return PROTOCOL_VERSION
    }

    private fun openPtyImpl(containerId: String?, rows: Int, cols: Int): ParcelFileDescriptor? {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId)) { "containerId inválido" }
        require(rows in 2..500 && cols in 2..500) { "dimensiones fuera de rango" }
        val root = containerDir(containerId)
        require(root.isDirectory) { "contenedor inexistente" }
        require(File(root, "bin/bash").exists()) { "rootfs no preparado" }
        // fail-closed Y mensaje accionable: sin proot o sin shim no hay guest.
        require(File(Shell.PROOT).isFile) {
            "proot no instalado: empuja el binario a ${Shell.PROOT} (paso 3.3 del manual)"
        }
        ensurePreloadCopied()

        closePtyLocked()

        // argv FIJO: proot + rootfs + shim bind-mounteado + bash login.
        // El shim se monta en /libopendex_preload.so (ruta del GUEST) porque
        // PROOT_LD_PRELOAD se resuelve dentro del contenedor.
        val argv = arrayOf(
            Shell.PROOT, "-R", root.absolutePath, "-w", "/root",
            "-b", "${Shell.PRELOAD_LIB}:$GUEST_PRELOAD",
            "/bin/bash", "--login",
        )
        val envp = arrayOf(
            "TERM=xterm-256color",
            "HOME=/root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG=C.UTF-8",
            "PROOT_TMP_DIR=${File(base(), "tmp").absolutePath}",
            "PROOT_LD_PRELOAD=$GUEST_PRELOAD",
            "OPENDEX_SESSION_DIR=$GUEST_SESSION_DIR",
        )

        // pty.c usa buffers static: la llamada se serializa con el lock
        // (el binder pool permite openPty concurrentes).
        val res: IntArray
        synchronized(lock) {
            res = ptySpawn(argv, envp, rows, cols) ?: throw IOException("forkpty falló")
            childPid = res[1]
            ptyContainer = containerId
            childStart = ptyStartTime(childPid)
        }

        // Monitor: reap del hijo (no bloquea el binder).
        Thread {
            val st = ptyWait(childPid)
            synchronized(lock) { childStart = 0L }
            log(containerId, "boot.log", "bash exited: $st\n")
        }.apply { isDaemon = true }.start()

        // adoptFd toma posesión del fd crudo SIN dup: el pfd queda como
        // propietario del lado servidor y el Binder dup-lica al parcelarlo
        // hacia el cliente.
        val pfd = ParcelFileDescriptor.adoptFd(res[0])
        synchronized(lock) { masterPfd = pfd }
        return pfd
    }

    private fun resizePtyImpl(rows: Int, cols: Int) {
        require(rows in 2..500 && cols in 2..500)
        val pfd = synchronized(lock) { masterPfd } ?: return
        ptyResize(pfd.fd, rows, cols)
    }

    private fun closePtyLocked() {
        synchronized(lock) {
            if (childPid > 0) {
                // Anti PID-reuse: solo señalizamos si el pid sigue siendo el
                // proceso que abrimos (mismo starttime, campo 22 de /proc/stat).
                if (childStart != 0L && ptyStartTime(childPid) == childStart) {
                    runCatching { android.system.Os.kill(childPid, 9) }
                }
                childPid = -1
                childStart = 0L
            }
            masterPfd?.runCatching { close() }
            masterPfd = null
            ptyContainer = null
        }
    }

    private fun runImpl(
        verb: String?, arg1: String?, arg2: String?, payload: ParcelFileDescriptor?,
    ): Int {
        return when (verb) {
            "stage_rootfs" -> stageRootfs(arg1, arg2, payload)
            "extract_rootfs" -> extractRootfs(arg1, arg2)
            "bootstrap" -> bootstrap(arg1)
            "apt_update" -> apt(arg1, listOf("apt-get", "update"))
            "apt_install" -> {
                requireValidPackage(arg2); apt(arg1, listOf("apt-get", "install", "-y", arg2!!))
            }
            "apt_remove" -> {
                requireValidPackage(arg2); apt(arg1, listOf("apt-get", "remove", "-y", arg2!!))
            }
            "apt_upgrade" -> apt(arg1, listOf("apt-get", "upgrade", "-y"))
            "ensure_sshd" -> ensureSshd(arg1)
            "sshd_restart" -> ensureSshd(arg1, force = true)
            "container_delete" -> containerDelete(arg1)
            "launcher_exec" -> launcherExec(arg1, arg2)
            "stop_display" -> stopDisplay(arg1)
            "settings_put" -> settingsPut(arg1, arg2)
            "pm_grant_wss" -> pmWriteSecureSettings(arg1, grant = true)
            "pm_revoke_wss" -> pmWriteSecureSettings(arg1, grant = false)
            else -> throw IllegalArgumentException("verb desconocido: $verb")
        }
    }

    private fun exchangeImpl(verb: String?, arg1: String?, arg2: String?): String {
        return when (verb) {
            "container_list" -> containerList()
            "desktop_list" -> desktopList(arg1)
            "alloc_display" -> allocDisplay(arg1)
            "start_xvfb" -> startXvfb(arg1, arg2)
            "start_vnc" -> startVnc(arg1, arg2)
            "sshd_status" -> sshdStatus(arg1)
            "snapshot_create" -> snapshotCreate(arg1, arg2)
            "snapshot_restore" -> snapshotRestore(arg1, arg2)
            "snapshot_list" -> snapshotList(arg1)
            "settings_get" -> settingsGet(arg1)
            else -> throw IllegalArgumentException("verb desconocido: $verb")
        }
    }

    private fun readLogImpl(containerId: String?, name: String?, maxBytes: Int): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(name != null && name in ALLOWED_LOGS) { "registro no permitido" }
        val f = File(containerDir(containerId), name)
        if (!f.isFile) return ""
        val cap = maxBytes.coerceIn(1, 65_536)
        val len = f.length()
        val start = if (len > cap) len - cap else 0L
        FileInputStream(f).use { fis ->
            fis.skip(start)
            val buf = ByteArray((len - start).toInt().coerceAtMost(cap))
            val n = fis.read(buf)
            return String(buf, 0, maxOf(n, 0), Charsets.UTF_8)
        }
    }

    // ---------------------------------------------------------- verbos run

    private fun stageRootfs(file: String?, sha256: String?, payload: ParcelFileDescriptor?): Int {
        require(file != null && FILE_NAME.matches(file)) { "nombre de fichero inválido" }
        require(sha256 != null && SHA256_HEX.matches(sha256)) { "hash inválido" }
        require(payload != null) { "payload requerido" }
        val dest = File(File(base(), "dl"), file)
        dest.parentFile!!.mkdirs()
        val md = MessageDigest.getInstance("SHA-256")
        payload.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { fis ->
                FileOutputStream(dest).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = fis.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        fos.write(buf, 0, n)
                    }
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        // Comparación en tiempo constante; se descarta el tarball sin verificar.
        val ok = MessageDigest.isEqual(
            sha256.toByteArray(Charsets.US_ASCII),
            got.toByteArray(Charsets.US_ASCII),
        )
        if (!ok) {
            dest.delete()
            return -2
        }
        return 0
    }

    private fun extractRootfs(file: String?, containerId: String?): Int {
        require(file != null && FILE_NAME.matches(file))
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val tarball = File(File(base(), "dl"), file)
        require(tarball.isFile) { "tarball inexistente" }
        val dest = containerDir(containerId)
        dest.mkdirs()
        // Tarball con SHA-256 ya verificado en stageRootfs: supply chain cerrado.
        // tar como no-root hace ruido de permisos (chown); el criterio REAL de
        // éxito es el contenido: bin/bash presente. Reintento tolerante antes
        // de declarar fallo.
        sh(listOf(TAR, "-xzf", tarball.absolutePath, "-C", dest.absolutePath))
        if (!File(dest, "bin/bash").exists()) {
            sh(listOf(
                TAR, "-xzf", tarball.absolutePath, "-C", dest.absolutePath,
                "--no-same-owner",
            ))
        }
        return if (File(dest, "bin/bash").exists()) {
            File(dest, ".ready").writeText("ok\n")
            0
        } else {
            recordDiag("extract: bin/bash ausente tras tar (extracción sin contenido)")
            -7
        }
    }

    private fun bootstrap(containerId: String?): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val root = containerDir(containerId)
        require(File(root, ".ready").isFile) { "rootfs no extraído" }
        val code = proot(root, containerId, listOf("apt-get", "update"))
        if (code != 0) return code
        return proot(
            root, containerId,
            listOf("apt-get", "install", "-y", "--no-install-recommends") +
                BOOTSTRAP_PACKAGES.split(" "),
            envExtra = listOf("DEBIAN_FRONTEND=noninteractive"),
        )
    }

    private fun apt(containerId: String?, argv: List<String>): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val root = containerDir(containerId)
        require(File(root, ".ready").isFile)
        return proot(root, containerId, argv, envExtra = listOf("DEBIAN_FRONTEND=noninteractive"))
    }

    private fun ensureSshd(containerId: String?, force: Boolean = false): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val root = containerDir(containerId)
        require(File(root, ".ready").isFile)
        if (!force && sshdStatus(containerId) == "RUNNING") return 0
        if (force && sshdStatus(containerId) == "RUNNING") {
            // Parada del anterior antes de forzar (kill de grupo de procesos).
            stopByPidfile(File(sessionDir(containerId), "sshd.pid"))
        }
        // Config CONSTANTE escrita directamente (sin exec: sin inyección posible).
        File(root, "etc/ssh/sshd_config").writeText(SSHD_CONFIG)
        File(root, "run/sshd").mkdirs()
        if (!File(root, "etc/ssh/ssh_host_ed25519_key").exists()) {
            proot(root, containerId, listOf("ssh-keygen", "-A"))
        }
        // sshd en PRIMER plano (-D) BAJO proot: si demonizara, el tracer
        // saldría y sshd perdería la traducción de rutas del contenedor.
        // El pid guardado es el del tracer (proot); se mata por grupo.
        val sdir = sessionDir(containerId).apply { mkdirs() }
        val pid = startBackground(
            root,
            guestArgv = listOf("/usr/sbin/sshd", "-D"),
            envExtra = emptyList(),
            logFile = File(sdir, "sshd.log"),
        )
        File(sdir, "sshd.pid").writeText(pid.toString())
        Thread.sleep(800) // arranque del listener
        return if (sshdStatus(containerId) == "RUNNING") 0 else -5
    }

    private fun containerDelete(containerId: String?): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val dir = containerDir(containerId)
        require(dir.isDirectory) { "contenedor inexistente" }
        // Guard: no borrar un contenedor en uso.
        if (ptyContainer == containerId) return -3
        dir.deleteRecursively()
        sessionDir(containerId).deleteRecursively()
        File(File(base(), "snap"), containerId).deleteRecursively()
        return 0
    }

    private fun launcherExec(containerId: String?, desktopId: String?): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(desktopId != null && DESKTOP_ID.matches(desktopId))
        val root = containerDir(containerId)
        val entry = File(root, "usr/share/applications/$desktopId.desktop")
        require(entry.isFile) { "entrada de escritorio inexistente" }
        val exec = parseExec(entry) ?: return -4
        // Allowlist ESTRICTA de binarios (doble validación: también en el cliente).
        if (!ALLOWED_BINARIES.matches(exec)) return -5
        val displayFile = File(sessionDir(containerId), "display")
        require(displayFile.isFile) { "sin display activo" }
        val display = displayFile.readText().trim()
        require(DISPLAY_NUM.matches(display)) { "display inválido" }
        return proot(
            root, containerId, listOf(exec),
            envExtra = listOf("DISPLAY=:$display", "XAUTHORITY=/root/.Xauthority"),
        )
    }

    private fun stopDisplay(containerId: String?): Int {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val sdir = sessionDir(containerId)
        // Kill de GRUPO de procesos: los pidfiles guardan el pid de setsid+proot
        // (tracer); matar solo al tracer dejaría a Xvfb/x11vnc huérfanos.
        stopByPidfile(File(sdir, "xvfb.pid"))
        stopByPidfile(File(sdir, "x11vnc.pid"))
        return 0
    }

    /** Mata el grupo de procesos del pid del pidfile (y el pid como fallback). */
    private fun stopByPidfile(pidFile: File) {
        if (!pidFile.isFile) return
        val pid = pidFile.readText().trim().toIntOrNull() ?: run {
            pidFile.delete(); return
        }
        pidFile.delete()
        if (pid <= 1) return // sanity: nunca señalizar pid 0/1/negativos del fichero
        runCatching { android.system.Os.kill(-pid, 9) } // -pid = grupo completo
        runCatching { android.system.Os.kill(pid, 9) }  // fallback individual
    }

    // ----------------------------------------------------- verbos exchange

    private fun containerList(): String =
        File(base(), "c").listFiles { f -> f.isDirectory }
            ?.map { it.name }
            ?.filter { Shell.CONTAINER_ID.matches(it) }
            ?.sorted()
            ?.joinToString("\n") ?: ""

    private fun desktopList(containerId: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val dir = File(containerDir(containerId), "usr/share/applications")
        val out = StringBuilder()
        dir.listFiles { f -> f.name.endsWith(".desktop") }?.sortedBy { it.name }?.forEach { f ->
            val name = parseName(f) ?: return@forEach
            val exec = parseExec(f) ?: return@forEach
            if (ALLOWED_BINARIES.matches(exec)) {
                out.append(f.name.removeSuffix(".desktop")).append('|')
                    .append(name.replace('|', ' ')).append('|').append(exec).append('\n')
            }
        }
        return out.toString()
    }

    private fun allocDisplay(containerId: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val sdir = sessionDir(containerId).apply { mkdirs() }
        val used = mutableSetOf<Int>()
        File(base(), "s").listFiles()?.forEach { c ->
            File(c, "display").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
                ?.let { used.add(it) }
        }
        for (n in 20..40) {
            if (n !in used) {
                File(sdir, "display").writeText(n.toString())
                return n.toString()
            }
        }
        return "NONE"
    }

    private fun startXvfb(containerId: String?, display: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(display != null && DISPLAY_NUM.matches(display))
        val root = containerDir(containerId)
        require(File(root, ".ready").isFile)
        val sdir = sessionDir(containerId).apply { mkdirs() }

        // xauth: cookie de 128 bits (16 bytes -> 32 hex) generada aquí.
        // La cookie viaja por STDIN (xauth source -), no por argv: nada
        // legible en /proc/<pid>/cmdline.
        val cookie = ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        proot(
            root, containerId, listOf("xauth", "source", "-"),
            envExtra = listOf("XAUTHORITY=/root/.Xauthority"),
            stdin = "add :$display . $cookie\n",
        )

        // Xvfb SIN TCP (-nolisten tcp) y CON -auth: el servidor X aplica la
        // cookie (XAUTHORITY solo la leen los clientes; -auth es lo que
        // protege el socket). setsid: grupo de procesos propio para poder
        // matar tracer+tracees de una vez.
        val log = File(sdir, "boot.log")
        val pid = startBackground(
            root,
            guestArgv = listOf(
                "/usr/bin/Xvfb", ":$display", "-nolisten", "tcp",
                "-auth", "/root/.Xauthority",
                "-screen", "0", "1280x800x24",
            ),
            envExtra = emptyList(),
            logFile = log,
        )
        File(sdir, "xvfb.pid").writeText(pid.toString())
        Thread.sleep(1_500) // espera fija de arranque (sin xdpyinfo aún)
        // Gestor de ventanas + una xterm de bienvenida: el escritorio muestra
        // algo utilizable desde el primer frame.
        startBackground(
            root,
            guestArgv = listOf("/usr/bin/openbox"),
            envExtra = listOf("DISPLAY=:$display", "XAUTHORITY=/root/.Xauthority"),
            logFile = log,
        )
        startBackground(
            root,
            guestArgv = listOf("/usr/bin/xterm"),
            envExtra = listOf("DISPLAY=:$display", "XAUTHORITY=/root/.Xauthority"),
            logFile = log,
        )
        return "OK"
    }

    private fun startVnc(containerId: String?, display: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(display != null && DISPLAY_NUM.matches(display))
        val root = containerDir(containerId)
        val sdir = sessionDir(containerId).apply { mkdirs() }

        // Contraseña VNC de 8 caracteres (límite del esquema DES de RFC 6143).
        val rnd = SecureRandom()
        val password = buildString {
            repeat(8) { append(VNC_ALPHABET[rnd.nextInt(VNC_ALPHABET.length)]) }
        }
        // La contraseña NO va en argv (visible en /proc/*/cmdline): passwdfile 0600.
        val passwdFile = File(sdir, "vnc.passwd")
        passwdFile.writeText(password)
        passwdFile.setReadable(false, false); passwdFile.setReadable(true, true)
        passwdFile.setWritable(false, false); passwdFile.setWritable(true, true)

        val log = File(sdir, "vnc.log")
        val pid = startBackground(
            root,
            guestArgv = listOf(
                "x11vnc", "-display", ":$display",
                "-localhost",          // SOLO 127.0.0.1
                "-rfbport", "0",       // puerto efímero; se parsea "PORT=" del log
                "-passwdfile", passwdFile.absolutePath,
                "-shared", "-forever", "-nossl",
            ),
            envExtra = listOf("DISPLAY=:$display", "XAUTHORITY=/root/.Xauthority"),
            logFile = log,
        )
        File(sdir, "x11vnc.pid").writeText(pid.toString())

        // Esperar el PORT= del log (hasta 10 s).
        repeat(50) {
            val m = Regex("PORT=(\\d+)").find(log.readText())
            if (m != null) return "${m.groupValues[1]}|$password"
            Thread.sleep(200)
        }
        recordDiag(
            "start_vnc: sin PORT= en 10 s; vnc.log: " +
                log.readText().takeLast(220).replace('\n', ' '),
        )
        return "FAIL"
    }

    private fun sshdStatus(containerId: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val pid = File(sessionDir(containerId), "sshd.pid")
            .takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
            ?: return "STOPPED"
        if (pid <= 1) return "STOPPED"
        return try {
            android.system.Os.kill(pid, 0) // señal 0: prueba de existencia
            "RUNNING"
        } catch (_: Exception) {
            "STOPPED"
        }
    }

    private fun snapshotCreate(containerId: String?, name: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(name != null && SNAPSHOT_NAME.matches(name))
        if (ptyContainer == containerId) return "BUSY" // guard: contenedor en uso
        val root = containerDir(containerId)
        require(File(root, ".ready").isFile)
        // Los snapshots viven FUERA del contenedor ($BASE/snap/<id>/): el
        // tarball nunca se auto-incluye y no dependemos de --exclude del tar.
        val dir = File(File(base(), "snap"), containerId).apply { mkdirs() }
        val tar = File(dir, "$name.tar.gz")
        val code = sh(listOf(TAR, "-czf", tar.absolutePath, "-C", root.absolutePath, "."))
        if (code != 0) return "FAIL"
        val hash = sha256OfFile(tar)
        File(dir, "$name.sha256").writeText("$hash\n")
        return hash
    }

    private fun snapshotRestore(containerId: String?, name: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        require(name != null && SNAPSHOT_NAME.matches(name))
        if (ptyContainer == containerId) return "BUSY"
        val root = containerDir(containerId)
        val snapDir = File(File(base(), "snap"), containerId)
        val tar = File(snapDir, "$name.tar.gz")
        val expected = File(snapDir, "$name.sha256")
        require(tar.isFile && expected.isFile) { "snapshot inexistente" }
        // La restauración EXIGE hash válido (nunca restaurar sin verificar).
        val ok = MessageDigest.isEqual(
            expected.readText().trim().toByteArray(Charsets.US_ASCII),
            sha256OfFile(tar).toByteArray(Charsets.US_ASCII),
        )
        if (!ok) return "HASH_MISMATCH"
        val tmp = File(root.parentFile, "${root.name}.restore-tmp")
        tmp.deleteRecursively(); tmp.mkdirs()
        if (sh(listOf(TAR, "-xzf", tar.absolutePath, "-C", tmp.absolutePath)) != 0) return "FAIL"
        val old = File(root.parentFile, "${root.name}.old")
        old.deleteRecursively()
        if (!root.renameTo(old)) return "FAIL"
        if (!tmp.renameTo(root)) {
            old.renameTo(root) // rollback best-effort
            return "FAIL"
        }
        old.deleteRecursively()
        return "OK"
    }

    private fun snapshotList(containerId: String?): String {
        require(containerId != null && Shell.CONTAINER_ID.matches(containerId))
        val dir = File(File(base(), "snap"), containerId)
        return dir.listFiles { f -> f.name.endsWith(".tar.gz") }
            ?.sortedBy { it.name }
            ?.joinToString("\n") { f ->
                val n = f.name.removeSuffix(".tar.gz")
                "$n " + (File(dir, "$n.sha256").takeIf { it.isFile }?.readText()?.trim() ?: "-")
            } ?: ""
    }

    // --------------------------------------------- settings/permiso (shell)

    /** Valor actual de overlay_display_devices ("" si no definido). */
    private fun settingsGet(key: String?): String {
        require(key == "overlay_display_devices") { "clave no permitida" }
        val raw = shCapture(listOf(SETTINGS, "get", "global", "overlay_display_devices")).trim()
        return if (raw == "null" || raw.isEmpty()) "" else raw
    }

    /** Escritura PERMITIDA solo del overlay, con valor de spec estricta. */
    private fun settingsPut(key: String?, value: String?): Int {
        require(key == "overlay_display_devices") { "clave no permitida" }
        require(value != null && value.length <= 256 && OVERLAY_SPECS.matches(value)) {
            "valor de overlay_display_devices inválido"
        }
        return sh(listOf(SETTINGS, "put", "global", "overlay_display_devices", value))
    }

    /** pm grant/revoke de WRITE_SECURE_SETTINGS: SOLO al paquete pineado. */
    private fun pmWriteSecureSettings(pkg: String?, grant: Boolean): Int {
        if (pkg == null || pkg != clientPackageName()) return -6
        return sh(
            listOf(
                PM, if (grant) "grant" else "revoke", pkg,
                "android.permission.WRITE_SECURE_SETTINGS",
            ),
        )
    }

    private fun shCapture(argv: List<String>): String {
        val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
        val out = ByteArrayOutputStream()
        runCatching { proc.inputStream.copyTo(out) }
        proc.waitFor(15, TimeUnit.SECONDS)
        return out.toString("UTF-8")
    }

    // ------------------------------------------------------------- helpers

    /**
     * Ejecuta un comando del contenedor vía proot (exec de binario separado).
     * stdin opcional para comandos que leen de entrada (p. ej. xauth source).
     */
    private fun proot(
        root: File,
        containerId: String,
        argv: List<String>,
        envExtra: List<String> = emptyList(),
        stdin: String? = null,
    ): Int {
        require(argv.isNotEmpty())
        ensureGuestRuntime()
        // argv interno = binarios/flags del contenedor (constantes o validados).
        val full = listOf(
            Shell.PROOT, "-R", root.absolutePath, "-w", "/root",
            "-b", "${Shell.PRELOAD_LIB}:$GUEST_PRELOAD",
        ) + argv
        val pb = ProcessBuilder(full).redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = "/root"
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["PROOT_TMP_DIR"] = File(base(), "tmp").absolutePath
        env["PROOT_LD_PRELOAD"] = GUEST_PRELOAD
        env["OPENDEX_SESSION_DIR"] = GUEST_SESSION_DIR
        envExtra.forEach { env[it.substringBefore('=')] = it.substringAfter('=') }
        val proc = pb.start()
        if (stdin != null) {
            proc.outputStream.use { it.write(stdin.toByteArray(Charsets.US_ASCII)) }
        } else {
            proc.outputStream.close()
        }
        return drainAndWait(proc, containerId, "apt.log")
    }

    /**
     * Proceso en background con pid propio (setsid+proot+Xvfb/x11vnc/sshd).
     * El pid capturado es el del setsid (líder del grupo); stopByPidfile mata
     * el grupo entero (-pid), que incluye a proot y a sus tracees.
     */
    private fun startBackground(
        root: File, guestArgv: List<String>, envExtra: List<String>, logFile: File,
    ): Int {
        ensureGuestRuntime()
        val full = listOf(
            SETSID, Shell.PROOT, "-R", root.absolutePath, "-w", "/root",
            "-b", "${Shell.PRELOAD_LIB}:$GUEST_PRELOAD",
        ) + guestArgv
        val pb = ProcessBuilder(full).redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = "/root"
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["PROOT_TMP_DIR"] = File(base(), "tmp").absolutePath
        env["PROOT_LD_PRELOAD"] = GUEST_PRELOAD
        env["OPENDEX_SESSION_DIR"] = GUEST_SESSION_DIR
        envExtra.forEach { env[it.substringBefore('=')] = it.substringAfter('=') }
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        val proc = pb.start()
        proc.outputStream.close()
        return pidOf(proc)
    }

    /** Prepara proot + shim del guest para CUALQUIER lanzamiento vía proot. */
    private fun ensureGuestRuntime() {
        require(File(Shell.PROOT).isFile) {
            "proot no instalado: empuja el binario a ${Shell.PROOT} (paso 3.3 del manual)"
        }
        ensurePreloadCopied()
    }

    /** pid del proceso hijo (java.lang.Process no lo expone en todas las APIs). */
    private fun pidOf(proc: java.lang.Process): Int = try {
        val f = proc.javaClass.getDeclaredField("pid")
        f.isAccessible = true
        f.getInt(proc)
    } catch (_: Exception) {
        -1
    }

    private fun drainAndWait(proc: java.lang.Process, containerId: String, logName: String): Int {
        val out = ByteArrayOutputStream()
        val reader = Thread { runCatching { proc.inputStream.copyTo(out) } }
            .apply { isDaemon = true }.also { it.start() }
        val done = proc.waitFor(15, TimeUnit.MINUTES)
        if (!done) proc.destroyForcibly()
        reader.join(2_000)
        log(containerId, logName, out.toString("UTF-8"))
        return if (done) proc.exitValue() else -1
    }

    private fun sh(argv: List<String>): Int {
        val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
        proc.outputStream.close()
        val ok = proc.waitFor(10, TimeUnit.MINUTES)
        if (!ok) proc.destroyForcibly()
        return if (ok) proc.exitValue() else -1
    }

    private fun packagesOfUid(uid: Int): List<String> =
        parsePmPackageLines(
            runCatching {
                shCapture(listOf(PM, "list", "packages", "--uid", uid.toString()))
            }.getOrDefault(""),
        )

    private fun log(containerId: String, name: String, text: String) {
        runCatching {
            File(containerDir(containerId), name).appendText(text.take(64 * 1024))
        }
    }

    private fun sha256OfFile(f: File): String =
        MessageDigest.getInstance("SHA-256").let { md ->
            FileInputStream(f).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = fis.read(buf); if (n < 0) break; md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }

    private fun requireValidPackage(p: String?) {
        require(p != null && PACKAGE_ID.matches(p)) { "packageId inválido" }
    }

    private fun parseName(f: File): String? =
        f.readLines().firstOrNull { it.startsWith("Name=") }
            ?.removePrefix("Name=")?.takeIf { it.isNotBlank() }

    /** Exec= del .desktop: primer token; sin campos %f/%u/%F/%U ni argumentos. */
    private fun parseExec(f: File): String? {
        val line = f.readLines().firstOrNull { it.startsWith("Exec=") } ?: return null
        val first = line.removePrefix("Exec=").trim().split(' ').firstOrNull() ?: return null
        if (first.startsWith('%')) return null
        return first.takeIf { it.isNotBlank() }
    }

    private fun ensureRuntimeDirs() {
        listOf("c", "dl", "s", "bin", "lib", "tmp").forEach { File(base(), it).mkdirs() }
    }

    /**
     * Copia el shim del GUEST (glibc, empaquetado en jniLibs) al árbol shell.
     * Fuente exacta: nativeLibraryDir del Context (requiere useLegacyPackaging
     * para que las .so se extraigan a disco). Sin Context, derivación por
     * `pm path`. El tag de versión fuerza la recopia al cambiar el binario
     * (limpia restos de versiones anteriores en el dispositivo).
     */
    private fun ensurePreloadCopied() {
        val dest = File(Shell.PRELOAD_LIB)
        val tagFile = File(Shell.LIB_DIR, ".preload_tag")
        if (dest.isFile && tagFile.isFile && tagFile.readText() == PRELOAD_TAG) return
        val src: File = context?.let { ctx ->
            File(ctx.applicationInfo.nativeLibraryDir, "libopendex_preload.so")
        } ?: run {
            val apk = shCapture(listOf(PM, "path", clientPackageName())).lines()
                .firstOrNull { it.startsWith("package:") }
                ?.removePrefix("package:")?.trim()
                ?: throw IllegalStateException("no se pudo localizar el APK")
            File(File(File(apk).parentFile, "lib"), "arm64/libopendex_preload.so")
        }
        require(src.isFile) {
            "libopendex_preload.so no está extraído en disco " +
                "(useLegacyPackaging) — ruta probada: ${src.parent}"
        }
        src.copyTo(dest, overwrite = true)
        dest.setExecutable(false, false); dest.setExecutable(true, true)
        dest.setReadable(false, false); dest.setReadable(true, true)
        tagFile.writeText(PRELOAD_TAG)
    }

    private fun clientPackageName(): String {
        // El paquete se re-deriva del uid fijado (nunca se confía en input).
        val uid = synchronized(lock) { pinnedUid }
        require(uid > 0)
        return packagesOfUid(uid).firstOrNull() ?: throw IllegalStateException("sin paquete")
    }
}

/** Extrae nombres de paquete de la salida de `pm list packages` (`package:x`). */
internal fun parsePmPackageLines(out: String): List<String> =
    Regex("package:([a-zA-Z0-9._]+)").findAll(out)
        .map { it.groupValues[1] }.distinct().toList()

/** Extrae los `userId=<n>` de `dumpsys package <pkg>`. */
internal fun parseDumpsysUserIds(out: String): Set<Long> =
    Regex("userId=(\\d+)").findAll(out)
        .map { it.groupValues[1].toLong() }.toSet()
