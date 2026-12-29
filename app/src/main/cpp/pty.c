/*
 * Copyright 2026 The OpenDex Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * pty.c — PTY nativa de OpenDex.
 *
 * forkpty + execve + TIOCSWINSZ + waitpid. Sin shell intermedio: el argv y el
 * envp los construye LinuxSessionService.kt con constantes y valores validados;
 * aquí solo se copian a buffers acotados y se ejecuta execve() directamente.
 * No hay logs (nada sensible a logcat).
 */
#include <jni.h>
#include <pty.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <unistd.h>

#define MAX_ARGS 64
#define MAX_ARG_LEN 4096
#define STAT_BUF 4096

/* Copia un jobjectArray de String a argv[] estilo C. Devuelve 0 si ok, -1 si
 * algún elemento excede los límites (fail-closed: no se trunca, se rechaza). */
static int copy_args(JNIEnv *env, jobjectArray arr, char storage[MAX_ARGS][MAX_ARG_LEN],
                     char *out[MAX_ARGS]) {
    if (arr == NULL) return -1;
    jsize n = (*env)->GetArrayLength(env, arr);
    if (n < 1 || n > MAX_ARGS) return -1;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
        if (s == NULL) return -1;
        const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
        if (utf == NULL) return -1;
        size_t len = strlen(utf);
        if (len == 0 || len >= MAX_ARG_LEN) {
            (*env)->ReleaseStringUTFChars(env, s, utf);
            return -1;
        }
        memcpy(storage[i], utf, len + 1);
        out[i] = storage[i];
        (*env)->ReleaseStringUTFChars(env, s, utf);
        (*env)->DeleteLocalRef(env, s);
    }
    out[n] = NULL;
    return 0;
}

/* static native ptySpawn(argv, envp, rows, cols) -> int[]{masterFd, pid} */
JNIEXPORT jintArray JNICALL
Java_com_vertil_opendex_shell_LinuxSessionService_ptySpawn(
        JNIEnv *env, jclass clazz, jobjectArray argvArr, jobjectArray envpArr,
        jint rows, jint cols) {
    (void) clazz;
    static char argvStorage[MAX_ARGS][MAX_ARG_LEN];
    static char envpStorage[MAX_ARGS][MAX_ARG_LEN];
    char *argv[MAX_ARGS + 1];
    char *envp[MAX_ARGS + 1];

    if (copy_args(env, argvArr, argvStorage, argv) != 0 ||
        copy_args(env, envpArr, envpStorage, envp) != 0) {
        return NULL; /* JNI lanza OutOfMemoryError/NULL -> el llamador ve excepción */
    }
    if (rows < 2) rows = 2; else if (rows > 500) rows = 500;
    if (cols < 2) cols = 2; else if (cols > 500) cols = 500;

    struct winsize win;
    memset(&win, 0, sizeof(win));
    win.ws_row = (unsigned short) rows;
    win.ws_col = (unsigned short) cols;

    int master = -1;
    pid_t pid = forkpty(&master, NULL, NULL, &win);
    if (pid < 0) {
        return NULL;
    }
    if (pid == 0) {
        /* Hijo: sin shell, sin reinterpretación de argv. execve directo. */
        execve(argv[0], argv, envp);
        _exit(127); /* exec falló: el master verá EOF inmediato. */
    }

    jint out[2];
    out[0] = master;
    out[1] = pid;
    jintArray res = (*env)->NewIntArray(env, 2);
    if (res == NULL) {
        close(master);
        return NULL;
    }
    (*env)->SetIntArrayRegion(env, res, 0, 2, out);
    return res;
}

/* static native ptyResize(fd, rows, cols) -> boolean */
JNIEXPORT jboolean JNICALL
Java_com_vertil_opendex_shell_LinuxSessionService_ptyResize(
        JNIEnv *env, jclass clazz, jint fd, jint rows, jint cols) {
    (void) env; (void) clazz;
    if (fd < 0 || rows < 2 || rows > 500 || cols < 2 || cols > 500) return JNI_FALSE;
    struct winsize win;
    memset(&win, 0, sizeof(win));
    win.ws_row = (unsigned short) rows;
    win.ws_col = (unsigned short) cols;
    /* TIOCSWINSZ entrega SIGWINCH al grupo en primer plano automáticamente. */
    return ioctl(fd, TIOCSWINSZ, &win) == 0 ? JNI_TRUE : JNI_FALSE;
}

/* static native ptyWait(pid) -> int (estado de waitpid, -1 error) */
JNIEXPORT jint JNICALL
Java_com_vertil_opendex_shell_LinuxSessionService_ptyWait(
        JNIEnv *env, jclass clazz, jint pid) {
    (void) env; (void) clazz;
    if (pid <= 0) return -1;
    int status = 0;
    for (;;) {
        pid_t r = waitpid((pid_t) pid, &status, 0);
        if (r == (pid_t) pid) return status;
        if (r < 0 && errno == EINTR) continue;
        return -1;
    }
}

/*
 * static native ptyStartTime(pid) -> long (jiffies del campo starttime)
 *
 * Deuda heredada resuelta aquí por construcción:
 *   - El campo "starttime" es el nº 22 de /proc/<pid>/stat CONTANDO DESDE EL
 *     INICIO de la línea (1-indexado).
 *   - Como "comm" (campo 2) va entre paréntesis y PUEDE CONTENER ESPACIOS, no
 *     se tokeniza la línea entera: se localiza el ÚLTIMO ')' y se tokeniza a
 *     partir de ahí. El primer token tras ')' es el campo 3 (state); por tanto
 *     starttime = token índice 22 - 3 = 19 (0-indexado) contando desde ')' .
 *   - Las dos lecturas (19 y 22) eran el mismo campo contado de dos formas;
 *     esta implementación usa la robusta (post-')', índice 19).
 */
JNIEXPORT jlong JNICALL
Java_com_vertil_opendex_shell_LinuxSessionService_ptyStartTime(
        JNIEnv *env, jclass clazz, jint pid) {
    (void) clazz;
    if (pid <= 0) return 0;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", (int) pid);
    FILE *f = fopen(path, "r");
    if (f == NULL) return 0;
    char buf[STAT_BUF];
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    buf[n] = '\0';

    char *close = strrchr(buf, ')');
    if (close == NULL) return 0;
    close++; /* primer carácter tras ')'; los tokens empiezan en el campo 3. */

    char *tok = strtok(close, " ");
    for (int i = 0; i < 19 && tok != NULL; i++) tok = strtok(NULL, " ");
    if (tok == NULL) return 0;
    return (jlong) strtoull(tok, NULL, 10);
}
