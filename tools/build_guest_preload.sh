#!/usr/bin/env bash
# Copyright 2026 The OpenDex Authors
# SPDX-License-Identifier: Apache-2.0
#
# Construye el shim LD_PRELOAD del GUEST (glibc aarch64) con zig cc pineado.
# El binario resultante se commitea en app/src/main/jniLibs/arm64-v8a/
# (jniLibs empaqueta y extrae cualquier lib*.so junto a las nativas NDK).
#
# ¿Por qué zig y no el NDK? El guest es Ubuntu glibc: el .so DEBE linkar
# contra glibc. Un .so bionic (NDK) en LD_PRELOAD rompería cada proceso del
# contenedor. zig cc permite pinar la versión de glibc (2.31) sin un
# toolchain cruzado completo.
#
# Uso:
#   tools/build_guest_preload.sh            # construye/actualiza el binario
#   tools/build_guest_preload.sh --check    # construye a tmp y compara (CI)
set -euo pipefail

ZIG_VERSION="0.13.0"
GLIBC="2.31"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SRC="$ROOT/native/preload.c"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a/libopendex_preload.so"
ZIG_DIR="${ZIG_DIR:-$ROOT/tools/cache/zig-$ZIG_VERSION}"

mkdir -p "$(dirname "$OUT")" "$ROOT/tools/cache"

if [[ ! -x "$ZIG_DIR/zig" ]]; then
    echo "[guest-preload] descargando zig $ZIG_VERSION…"
    curl -fsSL "https://ziglang.org/download/$ZIG_VERSION/zig-linux-x86_64-$ZIG_VERSION.tar.xz" \
        | tar -xJ -C "$ROOT/tools/cache"
    mv "$ROOT/tools/cache/zig-linux-x86_64-$ZIG_VERSION" "$ZIG_DIR"
fi

TARGET_TMP=""
if [[ "${1:-}" == "--check" ]]; then
    TARGET_TMP="$(mktemp -d)/libopendex_preload.so"
    mkdir -p "$(dirname "$TARGET_TMP")"
    OUT="$TARGET_TMP"
fi

echo "[guest-preload] compilando shim del guest (aarch64, glibc $GLIBC)…"
"$ZIG_DIR/zig" cc -target "aarch64-linux-gnu.$GLIBC" -O2 -fPIC -shared \
    -Wall -Wextra \
    -o "$OUT" "$SRC" -ldl

file "$OUT" | sed 's/^/[guest-preload] /'

if [[ -n "$TARGET_TMP" ]]; then
    COMMITTED="$ROOT/app/src/main/jniLibs/arm64-v8a/libopendex_preload.so"
    if [[ ! -f "$COMMITTED" ]]; then
        echo "[guest-preload] ERROR: falta el binario commiteado." >&2
        exit 1
    fi
    if ! cmp -s "$TARGET_TMP" "$COMMITTED"; then
        echo "[guest-preload] DRIFT: el binario commiteado difiere del rebuild." >&2
        echo "  Regenera con: tools/build_guest_preload.sh" >&2
        exit 1
    fi
    echo "[guest-preload] check OK: binario reproducible e idéntico."
else
    echo "[guest-preload] listo: $OUT"
fi
