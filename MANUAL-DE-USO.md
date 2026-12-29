# 📘 Manual de uso — OpenDex v0.1.0

Guía de usuario para la primera versión pública ("Primer Arranque").
Documentación técnica: [`ARQUITECTURA.md`](ARQUITECTURA.md) ·
informe de auditoría: [`AUDITORIA-OPENDEX.md`](AUDITORIA-OPENDEX.md).

> **Estado real de v0.1.0 (léelo primero):** es una **alpha**. Todo lo que
> describe este manual está implementado y compilado, pero la app aún no ha
> pasado el smoke test en un dispositivo físico. Si algo falla, reporta el
> `logcat` en [Issues](https://github.com/whiteh-hash/OpenDex/issues).

---

## 1. Qué es OpenDex

OpenDex pone un **escritorio Ubuntu** completo dentro de tu Android: una
terminal real, un store de paquetes APT y un escritorio gráfico X11, todo
corriendo en un contenedor **sin rootear el teléfono**. El privilegio
necesario (uid shell) lo aporta [Shizuku](https://shizuku.rikka.app/), una
app que **tú** instalas y autorizas — OpenDex nunca se auto-concede nada.

## 2. Requisitos

| Requisito | Detalle |
|---|---|
| Teléfono Android | 8.0+ (API 26), **arm64** — desde v0.2.0 el APK solo empaqueta arm64-v8a (el rootfs y proot son aarch64) |
| Shizuku | Instalado, activo y con permiso concedido a OpenDex |
| proot | Binario empujado una vez por ADB (paso 3.3) |
| Internet | Solo para crear el contenedor (~30 MB) e instalar paquetes |
| Espacio | ~500 MB libres recomendados |
| Teclado físico | Recomendado: la terminal y el escritorio reciben teclas de hardware (ver §10) |

## 3. Instalación

### 3.1 La app

Descarga `OpenDex-v0.1.0-debug.apk` de
[Releases](https://github.com/whiteh-hash/OpenDex/releases), instálalo
(permitiendo "orígenes desconocidos") o con `adb install OpenDex-v0.1.0-debug.apk`.

### 3.2 Shizuku

1. Instala Shizuku desde su [página oficial](https://shizuku.rikka.app/)
   (Play Store o GitHub).
2. Actívalo siguiendo su guía (por ADB o por "depuración inalámbrica" en
   Android 11+). Shizuku debe estar **corriendo** cada vez que uses OpenDex.
3. Al abrir OpenDex, pulsa **"Conceder Shizuku"** y acepta.

> Sin Shizuku activo, OpenDex se queda en "Shizuku: sin permiso" y no puede
> hacer nada: es por diseño (privilegio solo con tu autorización expresa).

### 3.3 proot (una sola vez)

En un PC con ADB y el teléfono conectado:

```bash
# En el repo de OpenDex (o descarga tools/fetch_proot.sh):
cd tools
./fetch_proot.sh aarch64
# Primera ejecución: imprime el SHA-256 y te pidepinearlo:
echo "<hash-impreso>  proot-v5.4.0-aarch64-static" > proot.sha256
./fetch_proot.sh aarch64        # ahora verifica contra el pin

# Empujarlo al teléfono (el directorio puede no existir aún):
adb shell mkdir -p /data/local/tmp/opendex/bin
adb push cache/proot-v5.4.0-aarch64-static /data/local/tmp/opendex/bin/proot
adb shell chmod 700 /data/local/tmp/opendex/bin/proot
```

El script **verifica el hash antes de instalar nada** (supply chain). Si
upstream no publica el estático de aarch64, el propio script imprime las
instrucciones para compilarlo desde el commit pineado.

## 4. Primer arranque

Al abrir OpenDex verás el estado de Shizuku y la lista (vacía) de
contenedores. No hay diálogos de permisos del sistema: el único permiso que
OpenDex te pedirá es el **consentimiento del overlay** (§7), y su botón
*Rechazar* lo revierte de verdad.

## 5. Crear un contenedor

1. Escribe un **id** en el campo "id contenedor": minúsculas y dígitos,
   1–16 caracteres (p. ej. `ubuntu1`).
2. Pulsa **Crear**. La app muestra las fases:
   `descargando ubuntu-base…` → `staging` → `extract` → `bootstrap` →
   `contenedor <id> listo`.

Qué ocurre por dentro: descarga el rootfs oficial de Ubuntu 26.04 (con
fallback automático a 24.04 noble) desde cdimage.ubuntu.com, **verifica el
SHA-256 contra el SHA256SUMS oficial** (dos veces: al descargar y al
transferirlo al servicio), lo extrae e instala el paquete base
(x11vnc, openbox, xterm, xauth, openssh-server…).

> Si el paso `bootstrap` falla con `fallo rc=-1`, lo más probable es que
> proot no esté instalado (paso 3.3). Instálalo, limpia
> `adb shell rm -rf /data/local/tmp/opendex/c/<id>` y vuelve a crearlo.

## 6. La terminal

Botón **Terminal** del contenedor: abre una shell de login (`bash`) real
dentro del contenedor, vía PTY nativa.

**Teclas soportadas** (teclado físico/conectado):

| Tecla | Efecto |
|---|---|
| Letras, números, símbolos ASCII | Tal cual (con mayúsculas) |
| Enter | Intro |
| Retroceso | Backspace (DEL) |
| Tab | Tabulador |
| Esc | Escape |
| Flechas | Secuencias de flecha |

**Prueba recomendada al estrenar** (valida PTY y contenedor):

```bash
uname -a        # debe decir: Linux localhost ... aarch64 GNU/Linux
echo hola
echo otra       # las dos líneas deben verse: el eco vive
```

## 7. El escritorio (vía RFB)

Botón **Escritorio**: arranca Xvfb (servidor X sin TCP, con cookie xauth de
128 bits), x11vnc **solo en 127.0.0.1** con contraseña aleatoria de un uso,
y conecta el cliente RFB propio. Verás el escritorio openbox y podrás:

- **Tocar** = clic izquierdo (mantener y arrastrar = arrastrar).
- **Teclado físico** = teclas del escritorio (Ctrl/Alt/Shift/Supra, F1–F12,
  Home/End/RePág/AvPág, Insert/Supr, flechas; la tecla Atrás = Esc).
- Al minimizar/perder foco se liberan todas las teclas (nada queda "pegado").

**Escritorio en overlay**: activa un display virtual (1600x900) mediante
`overlay_display_devices`. Es **infraestructura experimental** de la fase
siguiente: en v0.1.0 el escritorio se muestra en la pantalla del teléfono.
Al usarlo por primera vez aparece el diálogo de consentimiento:
*Aceptar* concede `WRITE_SECURE_SETTINGS` (vía Shizuku, solo a esta app);
*Rechazar* lo **revoca** y desactiva la función.

## 8. El store APT

Botón **Store**: catálogo curado (xterm, geany, pcmanfm, feh, x11-apps,
htop, nano) + instalación por id exacto. *Instalar/Quitar* ejecuta `apt`
dentro del contenedor y muestra el progreso en vivo (cola de apt.log).
Los ids se validan en la app **y** en el servicio (doble frontera).

## 9. Dónde viven los datos

```
/data/local/tmp/opendex/
├── c/<id>/            # contenedor (rootfs completo)
│   └── apt.log boot.log vnc.log sshd.log   # registros (tail vía app o adb)
├── snap/<id>/         # instantáneas tar.gz + .sha256 (FUERA del contenedor:
│                      #  un snapshot nunca se contiene a sí mismo)
├── dl/                # tarballs descargados (ya verificados)
├── s/<id>/            # sesión: display, pidfiles, vnc.passwd (0600)
├── bin/proot          # binario proot (paso 3.3)
├── lib/               # shim de seguridad del guest (glibc, copiado del APK)
└── tmp/
```

Todo esto lo posee el uid shell: **desinstalar la app NO lo borra** (ver §12).

## 10. Limitaciones conocidas de v0.1.0

Honestidad ante todo:

- **Terminal sin teclado en pantalla**: la entrada llega por teclado físico
  (el IME en pantalla llegará con el campo de entrada de la próxima fase).
- **Escritorio sin rueda ni click derecho**: v0.1.0 envía puntero con botón
  izquierdo y teclado; rueda/botón medios están en el enrutador pero sin
  gesto de UI todavía.
- **Snapshots, lanzadores .desktop e integración sshd**: el backend está
  construido y auditado (verbos allowlisted) pero **sin botones en la UI**;
  llegarán en la siguiente versión.
- **Compositor Wayland**: esqueleto de fase 3 (socket con SO_PEERCRED);
  el escritorio actual va por la vía RFB.
- **Xvfb**: espera fija de arranque; en teléfonos muy lentos la primera
  conexión del escritorio puede fallar (reintenta).

## 11. Seguridad — lo que OpenDex toca y no toca

| Toca (con tu consentimiento) | Nunca toca |
|---|---|
| `/data/local/tmp/opendex/**` | Tus fotos, contactos, mensajes |
| `overlay_display_devices` (solo su entrada, restaurando las ajenas) | AccessibilityService (no lo usa) |
| Paquetes APT **dentro** del contenedor | Otros apps o sus datos |
| sshd/x11vnc **solo en 127.0.0.1** | La red local (nada escucha hacia fuera) |

Contraseñas y secretos: la contraseña VNC es aleatoria por sesión, vive en
un fichero 0600 y nunca aparece en logs ni en la línea de comandos.

## 12. Desinstalación completa

1. Cierra OpenDex (la sesión Shizuku se desvincula sola).
2. Borra los datos del contenedor (no se borran solos):
   ```bash
   adb shell rm -rf /data/local/tmp/opendex
   ```
3. Desinstala la app como cualquier otra.
4. (Opcional) Detén/desinstala Shizuku.

## 13. Problemas frecuentes

| Síntoma | Causa probable → solución |
|---|---|
| "Shizuku: sin permiso" | Shizuku no corre o falta el permiso → ábrelo, actívalo, vuelve a OpenDex |
| "Terminal no disponible: <motivo>" | Desde v0.2.0 el mensaje incluye la CAUSA real (proot ausente, rootfs sin preparar, shim sin extraer…). Sigue el motivo; si no es claro, repórtalo tal cual |
| "falta contenedor válido" | Se abrió el escritorio sin contenedor → selecciónalo en la lista |
| "sesión no disponible" | El servicio murió → botón "Reintentar sesión" en la terminal |
| `fallo rc=-1` al crear | proot ausente → §3.3, limpia `c/<id>` y recrea |
| Terminal no responde | Sin teclado físico conectado (§10) |
| "error: x11vnc no arrancó" | Bootstrap incompleto o dispositivo lento → reintenta; si persiste: `adb shell cat /data/local/tmp/opendex/c/<id>/boot.log` |
| Instalación APK bloqueada | Permite "orígenes desconocidos" para tu navegador/archivador |
| `adb push` de proot falla | Falta `adb shell mkdir -p /data/local/tmp/opendex/bin` |
| "connect: el paquete no pertenece al uid llamante" (u otro código -1/-2/-3) | Desde v0.1.1 el mensaje incluye el diagnóstico real (uid visto, estrategia pm/dumpsys, PATH). Si persiste, reporta el mensaje completo en Issues |

## 14. Reportar problemas

Abre un [Issue](https://github.com/whiteh-hash/OpenDex/issues) con:
modelo de teléfono, versión de Android, versión de Shizuku, qué hiciste y
el `logcat` filtrado por OpenDex
(`adb logcat -s OpenDexSession` y el stack del crash).

---

<div align="center">

**OpenDex** · v0.1.0 "Primer Arranque" · Apache 2.0

[🖥️ README](README.md) · [🔧 Arquitectura](ARQUITECTURA.md) · [🔍 Auditoría](AUDITORIA-OPENDEX.md)

</div>
