# NOTICE — OpenDex

Copyright 2026 The OpenDex Authors

Este producto incluye software licenciado bajo Apache License 2.0
(© The OpenDex Authors, ver LICENSE).

## Componentes de terceros NO distribuidos dentro del APK

- **proot** (GPL-2.0+) — OpenDex ejecuta el binario `proot` como proceso
  separado (`exec`, sin enlazar ni vincular). No se redistribuye ningún
  código de proot dentro de este repositorio. La obtención del binario es
  manual y verificada por hash (`tools/fetch_proot.sh`). Oferta de fuente:
  ver THIRDPARTY.md.

- **Shizuku** (Apache 2.0, © RikkaApps) — OpenDex declara una dependencia
  de RUNTIME (`dev.rikka.shizuku:api`) para hablar con el servidor Shizuku
  que el usuario instale por su cuenta. El APK de Shizuku NO se empaqueta
  ni redistribuye aquí. "Shizuku" se usa de forma nominativa para
  referirse a ese proyecto.

- **Ubuntu base rootfs** — el sistema de ficheros raíz que OpenDex descarga
  en tiempo de instalación procede de los servidores oficiales de Canonical
  (cdimage.ubuntu.com) y se usa sin modificación del tarball; el contenido
  del contenedor está bajo sus propias licencias (Ubuntu y sus componentes).

## Dentro del contenedor (no forman parte del APK)

Los paquetes instalados por el usuario en el contenedor Ubuntu (x11vnc,
openbox, openssh-server, …) son programas independientes que se ejecutan
como procesos separados dentro del entorno proot; sus licencias aplican
dentro del contenedor y no afectan a la licencia de OpenDex.
