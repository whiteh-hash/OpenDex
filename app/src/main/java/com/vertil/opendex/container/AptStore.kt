// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.container

import com.vertil.opendex.shell.Session

/**
 * Store APT del contenedor. Los packageIds se validan aquí (UX) Y en el
 * servicio (frontera de seguridad) con la misma regex POSIX de nombres de
 * paquete Debian; no hay forma de pasar un paquete arbitrario.
 */
object AptStore {

    /** Nombre de paquete Debian: minúscula, dígitos, +, -, . */
    val PACKAGE_ID: Regex = Regex("^[a-z0-9][a-z0-9+.\\-]{0,199}$")

    /** Catálogo inicial curado (solo paquetes deb reales de Ubuntu). */
    val CATALOG: List<Pair<String, String>> = listOf(
        "xterm" to "Terminal X11",
        "geany" to "Editor de texto ligero",
        "pcmanfm" to "Gestor de ficheros",
        "feh" to "Visor de imágenes",
        "x11-apps" to "Utilidades X11 (xclock, xeyes…)",
        "htop" to "Monitor de procesos",
        "nano" to "Editor en terminal",
    )

    fun isValidPackage(id: String): Boolean = PACKAGE_ID.matches(id)

    fun update(session: Session, containerId: String): Int {
        require(isValidContainer(containerId))
        return session.run("apt_update", containerId)
    }

    fun install(session: Session, containerId: String, packageId: String): Int {
        require(isValidContainer(containerId))
        require(isValidPackage(packageId)) { "packageId inválido" }
        return session.run("apt_install", containerId, packageId)
    }

    fun remove(session: Session, containerId: String, packageId: String): Int {
        require(isValidContainer(containerId))
        require(isValidPackage(packageId)) { "packageId inválido" }
        return session.run("apt_remove", containerId, packageId)
    }

    fun upgrade(session: Session, containerId: String): Int {
        require(isValidContainer(containerId))
        return session.run("apt_upgrade", containerId)
    }

    /** Cola del log de apt para progreso en UI. */
    fun progress(session: Session, containerId: String, maxBytes: Int = 4_096): String =
        session.readLog(containerId, "apt.log", maxBytes)

    private fun isValidContainer(id: String): Boolean =
        com.vertil.opendex.Shell.CONTAINER_ID.matches(id)
}
