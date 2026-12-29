# Copyright 2026 The OpenDex Authors
# SPDX-License-Identifier: Apache-2.0
cmake_minimum_required(VERSION 3.22)
project(opendex_native)

# PTY del UserService (se carga desde LinuxSessionService).
add_library(opendex_pty SHARED pty.c)

# NOTA: el shim LD_PRELOAD del GUEST (native/preload.c) NO se construye aquí:
# debe linkar contra glibc (el guest es Ubuntu), no bionic. Se compila con
# tools/build_guest_preload.sh (zig cc aarch64-linux-gnu.2.31) y se empaqueta
# como jniLibs/arm64-v8a/libopendex_preload.so.
