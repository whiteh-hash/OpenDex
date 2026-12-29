/*
 * Copyright 2026 The OpenDex Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * preload.c — shim LD_PRELOAD fail-closed de OpenDex (~100 líneas).
 *
 * Objetivo: eliminar la superficie de sockets abstractos AF_UNIX dentro del
 * contenedor. En Android todos los procesos comparten el namespace de red y
 * los nombres abstractos son enumerables vía /proc/net/unix sin permisos de
 * filesystem; bind()/connect() abstracto no tiene autenticación de par.
 *
 * Reglas del shim:
 *   1. bind() sobre un socket abstracto:
 *      - Sin OPENDEX_SESSION_DIR en el entorno -> SE DENIEGA (EACCES). Fail-closed.
 *      - Con OPENDEX_SESSION_DIR -> se redirige a un socket de RUTA bajo ese
 *        directorio (nombre derivado por FNV-1a del nombre abstracto), con
 *        permisos 0700. La autenticación de par la hace el servidor real vía
 *        SO_PEERCRED.
 *   2. connect() a un abstracto -> mismo mapeo a ruta (simetría cliente/servidor).
 *
 * NOTA DE PLATAFORMA (lección R7): este .so se inyecta con PROOT_LD_PRELOAD
 * en procesos del GUEST (Ubuntu glibc), por lo que se compila con
 * tools/build_guest_preload.sh (zig cc -target aarch64-linux-gnu.2.31), NO
 * con el NDK (bionic). OPENDEX_SESSION_DIR es una ruta VISTA POR EL GUEST
 * (proot la traduce a su raíz); el shim crea el directorio si no existe.
 *
 * No se interfiere con ningún otro tipo de socket.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

#define OD_MAX_NAME 96 /* resto del nombre abstracto tras el byte 0 */

static int (*real_bind)(int, const struct sockaddr *, socklen_t);
static int (*real_connect)(int, const struct sockaddr *, socklen_t);

static void od_init(void) {
    if (real_bind == NULL || real_connect == NULL) {
        real_bind = dlsym(RTLD_NEXT, "bind");
        real_connect = dlsym(RTLD_NEXT, "connect");
    }
}

/* FNV-1a 64 sobre el nombre abstracto (sin el byte 0 inicial). */
static uint64_t od_fnv1a(const char *s, size_t n) {
    uint64_t h = 1469598103934665603ULL;
    for (size_t i = 0; i < n; i++) {
        h ^= (unsigned char) s[i];
        h *= 1099511628211ULL;
    }
    return h;
}

/* Crea el directorio de sesión una vez (EEXIST es correcto). La ruta es
 * vista por el guest: proot la traduce a la raíz del contenedor. */
static int od_dir_ready = 0;
static void od_ensure_dir(const char *dir) {
    if (!od_dir_ready) {
        mkdir(dir, 0700);
        od_dir_ready = 1;
    }
}

/* Construye la ruta de filesystem equivalente al abstracto dado.
 * Devuelve 0 y llena out (len includes NUL), o -1 si no cabe / sin env. */
static int od_map_path(const char *abstract_name, size_t name_len,
                       char *out, size_t out_len) {
    const char *dir = getenv("OPENDEX_SESSION_DIR");
    if (dir == NULL || dir[0] != '/' || name_len == 0 || name_len > OD_MAX_NAME) {
        return -1;
    }
    od_ensure_dir(dir);
    uint64_t h = od_fnv1a(abstract_name, name_len);
    int w = snprintf(out, out_len, "%s/abs-%016llx", dir, (unsigned long long) h);
    if (w < 0 || (size_t) w >= out_len) return -1;
    return 0;
}

/* Traduce sockaddr abstracta -> sockaddr de ruta. 1 = traducida, 0 = no
 * abstracta (usar original), -1 = denegar. */
static int od_translate(const struct sockaddr *addr, socklen_t len,
                        struct sockaddr_un *dst) {
    if (addr == NULL || addr->sa_family != AF_UNIX || len <= offsetof(struct sockaddr_un, sun_path)) {
        return 0;
    }
    const struct sockaddr_un *u = (const struct sockaddr_un *) addr;
    if (u->sun_path[0] != '\0') return 0; /* ya es de ruta: no tocar */

    /* Nombre abstracto: bytes desde sun_path[1] hasta el final de la longitud
     * útil (o hasta un \0 interno si el kernel lo respetara). */
    const char *name = u->sun_path + 1;
    size_t avail = (size_t) len - offsetof(struct sockaddr_un, sun_path) - 1;
    size_t name_len = strnlen(name, avail);
    if (name_len > OD_MAX_NAME) return -1;

    memset(dst, 0, sizeof(*dst));
    dst->sun_family = AF_UNIX;
    if (od_map_path(name, name_len, dst->sun_path, sizeof(dst->sun_path)) != 0) {
        return -1; /* sin env o nombre inválido: fail-closed */
    }
    return 1;
}

int bind(int fd, const struct sockaddr *addr, socklen_t len) {
    od_init();
    if (real_bind == NULL) { errno = EACCES; return -1; }

    struct sockaddr_un mapped;
    int r = od_translate(addr, len, &mapped);
    if (r < 0) { errno = EACCES; return -1; } /* abstracto sin sesión: DENIEGADO */
    if (r == 0) return real_bind(fd, addr, len);

    /* bind() AF_UNIX exige que la ruta NO exista (si existiera daría
     * EADDRINUSE), así que NO se crea placeholder: se hace bind primero y
     * chmod 0700 inmediatamente después. El directorio de sesión ya es 0700,
     * por lo que la ventana de carrera está contenida intra-sesión. */
    unlink(mapped.sun_path);
    int rc = real_bind(fd, (const struct sockaddr *) &mapped, sizeof(mapped));
    if (rc == 0) {
        chmod(mapped.sun_path, 0700);
    }
    return rc;
}

int connect(int fd, const struct sockaddr *addr, socklen_t len) {
    od_init();
    if (real_connect == NULL) { errno = EACCES; return -1; }

    struct sockaddr_un mapped;
    int r = od_translate(addr, len, &mapped);
    if (r < 0) { errno = EACCES; return -1; } /* fail-closed también en connect */
    if (r == 0) return real_connect(fd, addr, len);
    return real_connect(fd, (const struct sockaddr *) &mapped, sizeof(mapped));
}
