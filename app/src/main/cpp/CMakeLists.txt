# Copyright 2026 The OpenDex Authors
# SPDX-License-Identifier: Apache-2.0
cmake_minimum_required(VERSION 3.22)
project(opendex_native)

# PTY del UserService (se carga desde LinuxSessionService).
add_library(opendex_pty SHARED pty.c)

# Shim LD_PRELOAD que se inyecta en los procesos del contenedor vía
# PROOT_LD_PRELOAD. El fuente vive en native/preload.c (raíz del repo);
# se empaqueta en el APK para que el servicio lo copie a
# /data/local/tmp/opendex/lib/ en el primer uso.
add_library(opendex_preload SHARED
        ${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/preload.c)
