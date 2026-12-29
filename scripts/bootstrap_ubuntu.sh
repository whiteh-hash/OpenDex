#!/usr/bin/env bash
# Copyright 2026 The OpenDex Authors
# SPDX-License-Identifier: Apache-2.0
#
# bootstrap_ubuntu.sh — aprovisionamiento del rootfs Ubuntu base.
#
# NOTA DE SINCRONIZACIÓN: la MISMA lista de paquetes está embebida en
# LinuxSessionService.kt (BOOTSTRAP_PACKAGES), que es la ruta que usa la app
# en runtime (allowlist del servidor). Este script es la ruta de desarrollo
# y comprobación manual. Si cambias uno, cambia el otro.
#
# Rootfs objetivo: Ubuntu 26.04 LTS "Resolute Raccoon" arm64, con fallback
# auto-detectado a noble (24.04) — ver ContainerManager.kt.
#
# Uso (DENTRO del contenedor, vía proot):
#   proot -R <rootfs> -w /root /bin/bash /ruta/a/bootstrap_ubuntu.sh

set -euo pipefail

export DEBIAN_FRONTEND=noninteractive
export HOME=/root
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

echo "[opendex-bootstrap] actualizando índices…"
apt-get update

echo "[opendex-bootstrap] instalando paquetes base…"
# MANTENER SINCRONIZADO con BOOTSTRAP_PACKAGES (LinuxSessionService.kt).
apt-get install -y --no-install-recommends \
    x11vnc \
    xvfb \
    openbox \
    xterm \
    xauth \
    openssh-server \
    procps \
    less \
    vim-tiny \
    locales

echo "[opendex-bootstrap] limpiando caché de apt…"
apt-get clean

echo "[opendex-bootstrap] listo."
