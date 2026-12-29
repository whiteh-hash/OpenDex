// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import com.vertil.opendex.shell.Session

/**
 * Gestión del display virtual overlay (Settings.Global overlay_display_devices)
 * vía verbos allowlisted del UserService (uid shell).
 *
 * Lecciones aplicadas del género:
 *  - Al quitar la entrada propia se PRESERVAN las ajenas (nunca se
 *    reescribe el valor entero a vacío).
 *  - El borrado se hace en onDestroy con try/finally (prohibición §4).
 *  - La especificación propia usa una resolución poco habitual para reducir
 *    colisiones con entradas de otros (limitación del formato: no admite
 *    etiquetas; documentada en ARQUITECTURA.md).
 *
 * Requiere WRITE_SECURE_SETTINGS (que posee el uid shell), concedido SOLO
 * por el flujo de consentimiento explícito de MainActivity.
 */
object OverlayDisplay {

    /** Especificación propia: resolución 1600x900 a 280 dpi. */
    const val OWN_SPEC = "1600x900/280"

    private const val KEY = "overlay_display_devices"

    /** ¿Está ya presente nuestra entrada? (fun pura, testeada). */
    fun isOwnSpecPresent(current: String?): Boolean =
        current != null && current.split(',').map { it.trim() }.contains(OWN_SPEC)

    /**
     * Nuevo valor con nuestra entrada añadida, preservando las ajenas.
     * Devuelve null si no hay cambio (ya presente).
     */
    fun addOwnSpec(current: String?): String? {
        if (isOwnSpecPresent(current)) return null
        val others = current?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: emptyList()
        return (others + OWN_SPEC).joinToString(",")
    }

    /**
     * Nuevo valor SIN nuestra entrada (preserva las ajenas).
     * Devuelve null si no estaba presente.
     */
    fun removeOwnSpec(current: String?): String? {
        if (current == null) return null
        val parts = current.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val remaining = parts.filter { it != OWN_SPEC }
        if (remaining.size == parts.size) return null // no estaba
        return remaining.joinToString(",")
    }

    // ----------------------------------------------------- verbos shell

    /** Habilita el overlay virtual. Devuelve false si ya estaba. */
    fun enable(session: Session): Boolean {
        val current = session.exchange("settings_get", KEY)
        val next = addOwnSpec(current) ?: return false
        return session.run("settings_put", KEY, next) == 0
    }

    /** Deshabilita SOLO nuestra entrada. Idempotente. */
    fun disable(session: Session) {
        val current = session.exchange("settings_get", KEY)
        val next = removeOwnSpec(current) ?: return
        session.run("settings_put", KEY, next)
    }
}
