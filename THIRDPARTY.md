# THIRDPARTY — inventario de componentes no-Apache de OpenDex

Copyright 2026 The OpenDex Authors — SPDX-License-Identifier: Apache-2.0
(salvo lo expresamente listado aquí).

## Regla general

Todo el código FUENTE de este repositorio es Apache 2.0. Los componentes
copyleft existen SIEMPRE como procesos separados ejecutados vía `exec`
(proot) o como dependencias binarias de runtime gestionadas por Gradle.
Ningún código GPL se compila dentro del APK de OpenDex ni se enlaza contra
él.

## Inventario

| Componente | Licencia | Forma de uso | Contamina el APK |
|---|---|---|---|
| proot | GPL-2.0+ | Binario estático ejecutado por el servicio shell (`exec` de `/data/local/tmp/opendex/bin/proot`). Nunca enlazado, nunca incluido en el repo. | No |
| Shizuku (api) | Apache 2.0 | Dependencia Gradle de runtime; habla con el servidor Shizuku que instala el usuario. APK de Shizuku NO empaquetado. | No (Apache) |
| Ubuntu base rootfs | Ubuntu License / componentes | Tarball oficial descargado en instalación desde cdimage.ubuntu.com, verificado con SHA256SUMS oficial. Contenido vive en /data/local/tmp. | No |
| x11vnc, openbox, openssh-server, xterm… | GPL y otras | Paquetes apt instalados DENTRO del contenedor; procesos separados en runtime. No se distribuyen con OpenDex. | No |
| androidx / Jetpack Compose | Apache 2.0 | Dependencias de build estándar. | No (Apache) |
| libc (crate Rust) | MIT/Apache | Dependencia de build del compositor. | No |

## Oferta de fuente (proot, GPL-2.0+ §3)

OpenDex no distribuye proot (el binario lo obtiene cada usuario con
`tools/fetch_proot.sh` desde las releases oficiales o compilándolo). Si en
el futuro se llegara a distribuir un binario de proot junto a OpenDex, la
fuente completa estará disponible en:

- Upstream: https://github.com/proot-me/proot (commit pineado en
  `tools/fetch_proot.sh`, variable `PROOT_COMMIT`)

y se ofrecerá el código fuente correspondiente a cualquier destinatario
durante al menos tres años, conforme a la sección 3(b) de la GPL-2.0+.

## Nota sobre la marca "Shizuku"

Uso nominativo del nombre del proyecto para identificar la dependencia de
runtime. Ninguna afiliación ni respaldo por parte de RikkaApps.
