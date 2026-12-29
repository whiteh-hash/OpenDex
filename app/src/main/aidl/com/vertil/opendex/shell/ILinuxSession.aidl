// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
//
// Contrato del UserService de OpenDex. La implementación (LinuxSessionService)
// corre como uid shell (2000) en un proceso aparte, instanciada por Shizuku
// desde este mismo APK. El binder solo se entrega a la app solicitante, pero
// el servicio ADEMÁS verifica y fija el uid del cliente (defensa en profundidad):
// toda llamada exige connect() previo y el uid llamante debe coincidir con el
// fijado ahí.
//
// Todos los verbos de run()/exchange() son una allowlist del SERVIDOR; los
// argumentos se validan por verbo antes de construir argv. No existe ningún
// método de ejecución arbitraria.
package com.vertil.opendex.shell;

import android.os.ParcelFileDescriptor;

interface ILinuxSession {

    /** Registra al cliente verificando que clientPackage pertenece al uid llamante.
     *  DEBE llamarse antes que cualquier otro método.
     *  Devuelve la versión de protocolo (>= 1) o -1 si el paquete no coincide. */
    int connect(String clientPackage) = 1;

    /** Abre una PTY con shell de login del contenedor. Requiere connect() previo.
     *  El master fd se transfiere por Binder al cliente; el servicio conserva un
     *  dup propio para resizePty() y para el cierre ordenado. */
    ParcelFileDescriptor openPty(String containerId, int rows, int cols) = 2;

    /** Redimensiona la PTY abierta (TIOCSWINSZ). */
    void resizePty(int rows, int cols) = 3;

    /** start time del hijo (campo 22 de /proc/<pid>/stat, en jiffies) para
     *  detectar reciclaje de PID antes de señalizar. 0 si no hay hijo. */
    long childStartTime() = 4;

    /** Cierra la PTY actual (idempotente). */
    void closePty() = 5;

    /** Ejecuta un verbo de la allowlist. Devuelve 0 si ok, negativo ante error
     *  de validación, positivo = exit code del proceso lanzado.
     *  payload: fd opcional (p. ej. tarball de rootfs en stage_rootfs). */
    int run(String verb, String arg1, String arg2, in ParcelFileDescriptor payload) = 6;

    /** Igual que run() pero devuelve una cadena (listas, puertos, hashes). */
    String exchange(String verb, String arg1, String arg2) = 7;

    /** Lee la cola (últimos maxBytes) de un registro permitido del contenedor
     *  (apt.log, boot.log, vnc.log, sshd.log, snap.log). */
    String readLog(String containerId, String name, int maxBytes) = 8;

    /** Libera al cliente (idempotente). */
    void disconnect() = 9;

    /**
     * Diagnóstico del último fallo del uid LLAMANTE (solo ve el suyo).
     * Permitido ANTES de conectar: es la vía para saber por qué algo falló
     * (connect rechazado, openPty con argumentos inválidos, verbo con error…).
     */
    String diag() = 10;

    /**
     * Ciclo de vida Shizuku: el servidor de Shizuku invoca este método al
     * destruir el UserService. NO verifica connect() (el llamante es el
     * propio servidor, no el cliente). Implementa la limpieza (cerrar PTY).
     * Nota AIDL: si un método lleva código de transacción, TODOS deben llevarlo.
     */
    void destroy() = 16777114; // Destroy method defined by Shizuku server
}
