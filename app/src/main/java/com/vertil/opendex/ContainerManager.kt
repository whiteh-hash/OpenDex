// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import com.vertil.opendex.shell.Session
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Ciclo de vida del contenedor: descarga del rootfs oficial de Ubuntu,
 * verificación SHA-256 contra SHA256SUMS, staging por fd hacia el servicio
 * shell, extracción y bootstrap.
 *
 * Supply chain (lección del género):
 *  - La URL es SIEMPRE cdimage.ubuntu.com por HTTPS.
 *  - El hash esperado se lee del SHA256SUMS OFICIAL de la misma carpanta,
 *    nunca de un tercer sitio.
 *  - El tarball se verifica DOS veces: al descargar (aquí) y al staging
 *    (stage_rootfs en el servicio re-hashea el stream).
 */
object ContainerManager {

    /** Ubuntu 26.04 LTS; fallback auto-detectado a noble (24.04). */
    private val RELEASE_CANDIDATES = listOf("26.04", "noble")
    private const val CDIMAGE = "https://cdimage.ubuntu.com/ubuntu-base/releases"

    data class ContainerInfo(val id: String, val ready: Boolean)

    fun isValidId(id: String): Boolean = Shell.CONTAINER_ID.matches(id)

    fun list(session: Session): List<ContainerInfo> =
        session.exchange("container_list")
            .lines()
            .filter { it.isNotBlank() && isValidId(it) } // "ERR"/basura fuera
            .map { ContainerInfo(it, true) }

    /** Descarga ubuntu-base arm64 con verificación. Devuelve (fichero local, hash). */
    fun downloadRootfs(
        destDir: File,
        onProgress: (bytes: Long, total: Long) -> Unit = { _, _ -> },
    ): Pair<File, String> {
        var lastError: Exception? = null
        for (release in RELEASE_CANDIDATES) {
            try {
                return downloadRelease(release, destDir, onProgress)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("no se pudo descargar ubuntu-base", lastError)
    }

    private fun downloadRelease(
        release: String,
        destDir: File,
        onProgress: (bytes: Long, total: Long) -> Unit,
    ): Pair<File, String> {
        val dirUrl = "$CDIMAGE/$release/release/"
        val listing = httpGetText(dirUrl)
        // Fichero más reciente de ubuntu-base arm64 de esa carpeta.
        val names = Regex("ubuntu-base-[0-9.]+[0-9.]*-base-arm64\\.tar\\.gz")
            .findAll(listing).map { it.value }.distinct().sorted().toList()
        val fileName = names.lastOrNull()
            ?: throw IllegalStateException("sin tarball arm64 en $release")

        // Hash esperado: línea del SHA256SUMS oficial de la MISMA carpeta.
        val sums = httpGetText(dirUrl + "SHA256SUMS")
        val expected = sums.lines()
            .firstOrNull { it.endsWith(fileName) }
            ?.trim()?.split(Regex("\\s+"))?.first()
            ?: throw IllegalStateException("SHA256SUMS sin entrada para $fileName")

        // Descarga a caché de la app con digest en streaming.
        destDir.mkdirs()
        val dest = File(destDir, fileName)
        val conn = URL(dirUrl + fileName).openConnection() as HttpURLConnection
        conn.connectTimeout = 30_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        val md = MessageDigest.getInstance("SHA-256")
        try {
            val total = conn.contentLengthLong
            FileOutputStream(dest).use { fos ->
                conn.inputStream.use { fis ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        val n = fis.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        fos.write(buf, 0, n)
                        read += n
                        onProgress(read, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        // Validaciones básicas de sanidad antes de comparar el hash.
        if (dest.length() < 20L * 1024 * 1024 || dest.length() > 500L * 1024 * 1024) {
            dest.delete()
            throw IllegalStateException("tamaño del tarball fuera de rango")
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!MessageDigest.isEqual(
                expected.toByteArray(Charsets.US_ASCII),
                got.toByteArray(Charsets.US_ASCII),
            )
        ) {
            dest.delete()
            throw IllegalStateException("SHA-256 no coincide con SHA256SUMS oficial")
        }
        return dest to got
    }

    /** Crea un contenedor completo: stage + extract + bootstrap. */
    fun create(session: Session, id: String, tarball: File, sha256: String,
               onPhase: (String) -> Unit): Int {
        require(isValidId(id)) { "id de contenedor inválido" }
        onPhase("staging")
        ParcelFileDescriptorHolder.use(tarball) { pfd ->
            val rc = session.run("stage_rootfs", tarball.name, sha256, pfd)
            if (rc != 0) return rc
        }
        onPhase("extract")
        val rcExtract = session.run("extract_rootfs", tarball.name, id)
        if (rcExtract != 0) return rcExtract
        onPhase("bootstrap")
        return session.run("bootstrap", id)
    }

    fun delete(session: Session, id: String): Int {
        require(isValidId(id))
        return session.run("container_delete", id)
    }

    // ------------------------------------------------------------- http

    private fun httpGetText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        try {
            return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }
}

/** Helper mínimo para abrir el tarball como ParcelFileDescriptor en modo lectura. */
private object ParcelFileDescriptorHolder {
    inline fun use(file: File, block: (android.os.ParcelFileDescriptor) -> Unit) {
        val pfd = android.os.ParcelFileDescriptor.open(
            file, android.os.ParcelFileDescriptor.MODE_READ_ONLY,
        )
        try {
            block(pfd)
        } finally {
            pfd.close()
        }
    }
}
