#!/usr/bin/env bash
# Copyright 2026 The OpenDex Authors
# SPDX-License-Identifier: Apache-2.0
#
# fetch_proot.sh — obtención verificada del binario estático de proot
# (GPL-2.0+, usado POR EXEC, nunca enlazado; ver THIRDPARTY.md).
#
# Flujo "hashes impresos" (supply chain):
#   1. Primera ejecución: descarga e IMPRIME el SHA-256. NO instala nada.
#   2. El mantenedor copia ese hash a tools/proot.sha256 (el pin).
#   3. Ejecuciones siguientes: verifican el pin y fallan si no coincide.
#
# Nunca se hace pipe de curl a shell. Todo por HTTPS.

set -euo pipefail

ARCH="${1:-aarch64}"
PROOT_VERSION="v5.4.0"
PROOT_COMMIT="7bedb72947a75f4b785c45e2a5f2b3f6a2f6cfcb"
BASE_URL="https://github.com/proot-me/proot/releases/download"
HERE="$(cd "$(dirname "$0")" && pwd)"
PIN_FILE="$HERE/proot.sha256"
CACHE_DIR="$HERE/cache"
ARTIFACT="proot-${PROOT_VERSION}-${ARCH}-static"

mkdir -p "$CACHE_DIR"

echo "[fetch_proot] artefacto: $ARTIFACT"
echo "[fetch_proot] pin: $PIN_FILE"

URL="$BASE_URL/$PROOT_VERSION/$ARTIFACT"
DEST="$CACHE_DIR/$ARTIFACT"

# NOTA HONESTA: las releases oficiales de proot-me publican el estático de
# x86_64 de forma estable; para aarch64 la vía fiable es compilar desde el
# commit pineado (make -C src proot). Este script intenta el artefacto y,
# si no existe, imprime las instrucciones exactas de build desde fuente.
# En NINGÚN caso se omite la verificación de hash.

if curl -fsSL --retry 2 -o "$DEST" "$URL"; then
    echo "[fetch_proot] descargado."
else
    rm -f "$DEST"
    cat >&2 <<EOF
[fetch_proot] El artefacto $ARTIFACT no está disponible upstream.
Compila desde fuente (commit pineado $PROOT_COMMIT):

  git clone https://github.com/proot-me/proot.git /tmp/proot
  cd /tmp/proot && git checkout $PROOT_COMMIT
  make -C src proot          # requiere toolchain aarch64 (o zig cc)
  sha256sum src/proot        # <- pina este hash en $PIN_FILE
  cp src/proot $DEST

EOF
    exit 2
fi

HASH="$(sha256sum "$DEST" | awk '{print $1}')"
echo "[fetch_proot] SHA-256: $HASH"

if [[ ! -f "$PIN_FILE" ]]; then
    cat >&2 <<EOF
[fetch_proot] PRIMERA EJECUCIÓN. Pina el hash ejecutando:

  echo "$HASH  $ARTIFACT" > "$PIN_FILE"

y vuelve a ejecutar este script para verificar.
EOF
    exit 3
fi

EXPECTED="$(awk '{print $1}' "$PIN_FILE")"
if [[ "$HASH" != "$EXPECTED" ]]; then
    echo "[fetch_proot] ERROR: hash no coincide con el pin." >&2
    echo "  pin:     $EXPECTED" >&2
    echo "  descarg: $HASH" >&2
    rm -f "$DEST"
    exit 4
fi

echo "[fetch_proot] verificado contra el pin. Instalación manual:"
echo "  adb push $DEST /data/local/tmp/opendex/bin/proot"
echo "  adb shell chmod 700 /data/local/tmp/opendex/bin/proot"
