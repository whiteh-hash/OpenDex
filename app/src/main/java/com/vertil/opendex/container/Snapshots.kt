// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.container

import com.vertil.opendex.Shell
import com.vertil.opendex.shell.Session

/**
 * Snapshots del contenedor: tar.gz + SHA-256 registrado + guard de contenedor
 * en uso. La restauración SIEMPRE verifica el hash antes de extraer (lo hace
 * el servicio; aquí se comprueba el contrato).
 */
object Snapshots {

    val NAME: Regex = Regex("^[a-z0-9_-]{1,32}$")

    data class Snapshot(val name: String, val sha256: String)

    /**
     * Guard puro (testeado): ¿se puede snapshotear un contenedor en este
     * estado? Un contenedor con sesión abierta (PTY) NUNCA se snapshot-a.
     */
    fun canSnapshot(containerInUse: Boolean): Boolean = !containerInUse

    fun canRestore(containerInUse: Boolean): Boolean = !containerInUse

    fun isValidName(name: String): Boolean = NAME.matches(name)

    /** Crea un snapshot; devuelve el sha256, "BUSY" o "FAIL". */
    fun create(session: Session, containerId: String, name: String): String {
        require(Shell.CONTAINER_ID.matches(containerId))
        require(isValidName(name)) { "nombre de snapshot inválido" }
        return session.exchange("snapshot_create", containerId, name)
    }

    /** Restaura; "OK", "BUSY", "HASH_MISMATCH" o "FAIL". */
    fun restore(session: Session, containerId: String, name: String): String {
        require(Shell.CONTAINER_ID.matches(containerId))
        require(isValidName(name)) { "nombre de snapshot inválido" }
        return session.exchange("snapshot_restore", containerId, name)
    }

    fun list(session: Session, containerId: String): List<Snapshot> {
        require(Shell.CONTAINER_ID.matches(containerId))
        return session.exchange("snapshot_list", containerId)
            .lines()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.trim().split(' ')
                if (parts.size == 2 && isValidName(parts[0])) {
                    Snapshot(parts[0], parts[1])
                } else {
                    null
                }
            }
    }
}
