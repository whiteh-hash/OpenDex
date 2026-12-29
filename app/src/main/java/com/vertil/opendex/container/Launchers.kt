// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.container

import com.vertil.opendex.Shell
import com.vertil.opendex.shell.Session

/**
 * Lanzadores de apps de escritorio del contenedor a partir de sus entradas
 * .desktop. ALLOWLIST ESTRICTA (lección del género: componentes exportados
 * reenviando extras sin validar):
 *  - desktopId validado por regex y EXISTENCIA en el escaneo del servidor.
 *  - el binario del Exec= debe caer bajo /usr/bin, /bin, /usr/local/bin o
 *    /usr/games (regex compartida con el servicio, que re-valida).
 *  - jamás se reenvían argumentos del Exec= (v1: solo el binario).
 */
object Launchers {

    /** Igual que ALLOWED_BINARIES del servicio (doble validación). */
    val ALLOWED_BINARIES: Regex =
        Regex("^/(usr/)?(bin|local/bin|games)/[a-z0-9._+-]{1,64}$")

    val DESKTOP_ID: Regex = Regex("^[a-zA-Z0-9._-]{1,64}$")

    data class DesktopEntry(val id: String, val name: String, val exec: String)

    fun isValidDesktopId(id: String): Boolean = DESKTOP_ID.matches(id)

    fun isAllowedBinary(path: String): Boolean = ALLOWED_BINARIES.matches(path)

    /**
     * Limpieza del campo Exec= (fun pura, testeada): primer token, sin
     * campos %f/%u/%F/%U/%k, sin argumentos. Null si no queda nada válido.
     */
    fun sanitizeExec(execLine: String): String? {
        val first = execLine.trim().split(' ').firstOrNull() ?: return null
        if (first.startsWith('%')) return null
        if (!first.startsWith('/')) return null
        return first.takeIf { isAllowedBinary(it) }
    }

    fun list(session: Session, containerId: String): List<DesktopEntry> {
        require(Shell.CONTAINER_ID.matches(containerId))
        return session.exchange("desktop_list", containerId)
            .lines()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.split('|')
                if (parts.size == 3 &&
                    isValidDesktopId(parts[0]) && isAllowedBinary(parts[2])
                ) {
                    DesktopEntry(parts[0], parts[1], parts[2])
                } else {
                    null
                }
            }
    }

    fun launch(session: Session, containerId: String, desktopId: String): Int {
        require(Shell.CONTAINER_ID.matches(containerId))
        require(isValidDesktopId(desktopId)) { "desktopId inválido" }
        return session.run("launcher_exec", containerId, desktopId)
    }
}
