# ARQUITECTURA — OpenDex

Copyright 2026 The OpenDex Authors — SPDX-License-Identifier: Apache-2.0

Documento normativo del proyecto: modelo de amenazas, las 16 piezas del
pipeline, checklist de seguridad obligatorio y exclusiones razonadas. Los
valores de identidad (nombre, paquete, licencia, stack, rootfs) están fijados
en el handoff del proyecto y NO se re-derivan aquí.

---

## 1. Cadena de privilegio

```
Usuario ──instala/autoriza──▶ Shizuku (uid shell 2000)
   Shizuku ──bindUserService──▶ LinuxSessionService (proceso aparte, uid shell)
      LinuxSessionService ──exec──▶ proot (binario GPL separado)
         proot ──PROOT_LD_PRELOAD──▶ procesos del contenedor (uid shell real)
      LinuxSessionService ──exec──▶ Xvfb / x11vnc / sshd / apt (en contenedor)
App (uid propio) ◀──binder ILinuxSession──▶ LinuxSessionService
App ◀──RFB TCP 127.0.0.1──▶ x11vnc (en contenedor, con contraseña aleatoria)
```

Reglas no negociables:

1. **Nada de auto-escala de privilegios.** WRITE_SECURE_SETTINGS solo se
   concede por el diálogo de consentimiento de MainActivity; **Rechazar
   REVIERTE** (pm revoke) y desactiva la función (MainActivity.kt,
   `onConsentAccept` / `onConsentDecline`). El gate de prefs solo se abre si
   `pm grant` devolvió 0. Nota honesta: la escritura de settings va por
   Shizuku (uid shell, que ya tiene el permiso), así que el grant a la app
   es también simbólico — el gate REAL es el consentimiento persistido y la
   autorización Shizuku del usuario. No hay AccessibilityService en ningún
   punto.
2. **El servidor no confía en el cliente.** Aunque Shizuku solo entrega el
   binder a la app solicitante (vía ShizukuProvider, protegido con el
   permiso signature INTERACT_ACROSS_USERS_FULL), LinuxSessionService fija
   el uid llamante en `connect()` y lo exige en TODOS los demás métodos
   (`enforce()`). La verificación usa `PackageManager.getPackagesForUid()`
   con el Context que Shizuku entrega al UserService (API de plataforma;
   fallback a shell dual solo sin Context). Un binder filtrado a otra app
   es inútil.
3. **Sin ejecución arbitraria.** `run()`/`exchange()` son allowlists de
   verbos; cada verbo construye argv con constantes + argumentos validados
   por regex. Jamás `sh -c`; jamás strings concatenadas.
4. **Ninguna excepción cruza el binder.** Una excepción no capturada en un
   método AIDL MATA el proceso del UserService. Todos los overrides de
   LinuxSessionService devuelven errores por contrato (null / negativo /
   "ERR"); las validaciones (`require`) viven en la implementación y se
   traducen antes de responder.

## 2. Modelo de amenazas (resumen)

| Amenaza | Control | Dónde |
|---|---|---|
| Otra app obtiene el binder del UserService | uid-gate en cada método | LinuxSessionService.enforce() |
| Excepción en el servidor mata el UserService | ningún throw cruza el binder; errores por contrato (null/-1/"ERR") | overrides de LinuxSessionService |
| Inyección de comandos vía argumentos | argv array + regex por verbo; sin shell | LinuxSessionService (todos los verbos) |
| Supply chain del rootfs | SHA256SUMS oficial + doble verificación (descarga y staging) | ContainerManager.kt, stage_rootfs |
| Supply chain de proot | flujo "hashes impresos" con pin | tools/fetch_proot.sh |
| Compositor en socket enumerable sin auth (ALTO #1 del género) | socket de RUTA con nombre SecureRandom 128b + SO_PEERCRED + allowlist uid; puente JNI con nombres Java_... alineados | rust/src/lib.rs |
| Abstract sockets del contenedor | shim LD_PRELOAD fail-closed compilado para GLIBC del guest (zig cc aarch64-linux-gnu.2.31, en jniLibs; un .so bionic rompería cada proceso del contenedor), inyectado con `-b` + PROOT_LD_PRELOAD (rutas del guest); sin OPENDEX_SESSION_DIR se DENIEGAN; con sesión, bind primero y chmod 0700 después (sin placeholder: bind(2) exige ruta inexistente) | native/preload.c, tools/build_guest_preload.sh |
| Escritorio visible en la red | x11vnc -localhost (127.0.0.1) + contraseña aleatoria de 8 chars en passwdfile 0600 (nunca en argv, nunca en mensajes de error) | start_vnc, VncSession |
| X11 remoto | Xvfb -nolisten tcp + -auth (la cookie la aplica el SERVIDOR X; XAUTHORITY solo la leen clientes) + cookie 128 bits por stdin de xauth | startXvfb |
| Procesos del contenedor huérfanos al parar | setsid: pidfiles guardan el líder del grupo; kill(-pid) mata tracer (proot) + tracees juntos | stopByPidfile, startBackground |
| sshd pierde la traducción proot | sshd -D en primer plano BAJO proot (el tracer no sale) | ensureSshd |
| Overlay display que contamina settings ajenos | solo se añade/quita la spec propia; restore preserva las ajenas; finally en onDestroy | OverlayDisplay.kt, DesktopActivity.onDestroy |
| PID reuse al señalizar la PTY | campo 22 de /proc/stat comparado antes de kill | closePtyLocked(), pty.c ptyStartTime |
| Tokens/passwords en logs | cero logging de secreto: logs solo de apt/boot/vnc/sshd/snap con allowlist de nombres | readLog + ALLOWED_LOGS |
| Bloqueo del hilo principal | arranque del escritorio y keepAlive de sshd en hilos de fondo | DesktopActivity.startDesktop, Integrations |
| Fallos silenciosos | cada catch de run/exchange/openPty registra diagnóstico por uid; `diag()` lo expone y la UI lo muestra | LinuxSessionService, Session.diag() |
| .so nunca extraídas a disco | useLegacyPackaging=true; el shim se copia desde nativeLibraryDir con tag de versión (recopia al cambiar) | app/build.gradle.kts, ensurePreloadCopied |

## 3. Las 16 piezas del pipeline

| # | Pieza | Archivos |
|---|---|---|
| 1 | Privilegio + consentimiento | Shell.kt, MainActivity.kt (diálogo Accept/Decline-revierte) |
| 2 | UserService sobre Shizuku + AIDL uid-gated | ILinuxSession.aidl, LinuxSessionService.kt, app/build.gradle.kts (aidl=true) |
| 3 | PTY nativa | cpp/pty.c (forkpty+execve+TIOCSWINSZ+waitpid+starttime), CMakeLists.txt |
| 4 | Contrato de sesión | Session.kt (connect→openPty, fd-owner documentado) |
| 5 | Gestión de contenedores | ContainerManager.kt |
| 6 | Descarga + verificación de rootfs | ContainerManager.kt (SHA256SUMS de cdimage, 26.04→noble) |
| 7 | Extracción + bootstrap | verbos extract_rootfs/bootstrap; scripts/bootstrap_ubuntu.sh (ruta manual) |
| 8 | proot por exec | argv en openPty/proot(); tools/fetch_proot.sh (pin de hash) |
| 9 | Shim LD_PRELOAD fail-closed | native/preload.c |
| 10 | Sesión X11 | X11Session.kt + verbos alloc_display/start_xvfb (xauth 128b) |
| 11 | Sesión VNC | VncSession.kt + verbo start_vnc (loopback + passwdfile 0600) |
| 12 | Cliente RFB propio | RfbClient.kt (RFC 6143: VNCAuth DES, Raw/CopyRect/DesktopSize) |
| 13 | Entrada | Keymap.kt, InputRouting.kt (releaseAll, rueda como pulsos) |
| 14 | Escritorio + overlay | DesktopActivity.kt, OverlayDisplay.kt |
| 15 | Compositor Wayland (fase 3, esqueleto) | rust/Cargo.toml, rust/src/lib.rs, WaylandCompositor.kt |
| 16 | Extensión de contenedor | container/AptStore.kt, container/Snapshots.kt, container/Launchers.kt, desktop/Integrations.kt (sshd loopback + keepAlive), ui/StoreScreen.kt, TerminalScreen.kt |

## 4. Lecciones de la auditoría del género → controles OpenDex

Los tres ALTOS del proyecto de referencia y su cierre por diseño:

| Hallazgo del género | Control en OpenDex |
|---|---|
| [ALTO] Compositor Wayland en socket abstracto sin credenciales (compositor.c:3119+) | Socket de ruta + nombre 128 bits + SO_PEERCRED + allowlist (rust/src/lib.rs `peer_uid`/`uid_allowed`); shim que prohíbe abstractos en el contenedor |
| [ALTO] AccessibilityService auto-habilitado (MainActivity 1605+, MirrorService 285+) | Sin AccessibilityService. Shizuku requiere autorización expresa del usuario; consentimiento con Decline que revierte |
| [ALTO] Claves de protocolo traducidas por i18n (DrivingCarAppService 296+) | OpenDex no localiza NINGUNA clave de protocolo: verbos y claves son literales constantes |

MEDIOS aplicados como controles:

| Hallazgo del género | Control en OpenDex |
|---|---|
| RuntimeBinder sin uid-check | enforce() en TODOS los métodos AIDL |
| HiddenApiBypass wildcard | No se usa HiddenApiBypass: solo APIs públicas (+ reflexión del campo pid de java.lang.Process, java.*, no restringida) |
| Cast HTTP 0.0.0.0 con token en URL | Sin Cast; el único socket TCP es x11vnc en 127.0.0.1 |
| Componentes exportados sin permission | Único exportado: MainActivity (requisito launcher), que ignora intents entrantes |
| VNC/sshd expuestos | x11vnc -localhost; sshd ListenAddress 127.0.0.1, sin PasswordAuthentication, sin root |

## 5. Exclusiones razonadas (lo que NO se replica)

1. **Companions Plasma/Cardex (~22k LOC)**: superficie enorme para un valor
   que la vía RFB cubre con el DesktopActivity propio; coste de mantener
   protocolos de mensajería dedicados.
2. **GPU VirGL/Turnip**: requiere KGSL del kernel real y drivers Mesa
   embebidos; fuera del alcance de la fase actual. El compositor Rust deja
   la puerta abierta (fase 3+).
3. **ADB wireless pairing embebido**: Shizuku ya cubre el privilegio con
   consentimiento explícito del usuario; duplicarlo es superficie de ataque
   (la canceló el proyecto: decisión §2.4 del handoff).
4. **Samsung settings / temas de teclado OEM**: cosméticos, atados a un
   fabricante, sin valor general.
5. **Debian 13 como rootfs**: se usa Ubuntu LTS (26.04 → noble), decisión
   §2.3; Debian es la elección del proyecto de referencia, no la nuestra.

## 6. Riesgos residuales aceptados (documentados)

- **Contraseña VNC de 8 caracteres**: límite del esquema DES de RFC 6143.
  Mitigado por loopback + puerto efímero + vida corta de sesión. Cualquier
  app local podría intentar fuerza bruta contra 127.0.0.1; el alfabeto sin
  caracteres ambiguos da ~53^8 ≈ 6.2e13 combinaciones.
- **Colisión de spec overlay**: el formato overlay_display_devices no admite
  etiquetas; se usa "1600x900/280" (resolución poco común) y solo se
  elimina la entrada EXACTA propia.
- **pidfile kills sin verificación de starttime**: stop_display/ensure_sshd
  matan por pidfile (grupo de procesos) con sanity pid>1 pero sin comparar
  starttime, a diferencia de la PTY. Los pidfiles viven en dirs de sesión
  0700 del uid shell; la ventana de PID-reuse es mínima. Hardening futuro.
- **pidOf por reflexión**: campo pid de java.lang.ProcessImpl (java.*, no
  bloqueado por hidden-API); si la plataforma lo cambia, falla a -1 y las
  paradas por pid degradan (los procesos quedan hasta el kill del servicio).
- **setsid puede bifurcar si el hijo ya es líder de grupo**: ProcessBuilder
  no crea líderes de grupo, así que setsid exec-a en el mismo pid; si un OEM
  raro lo cambiara, el pid del pidfile sería el de setsid (que muere tras
  exec) y el kill de grupo fallaría — detectable porque stop_display no
  libera el puerto. Deuda de verificación en dispositivo.
- **Snapshots: ventana no atómica**: la restauración usa rename en dos
  pasos con rollback best-effort; un kill en el medio deja .old/.
- **~~Sin wrapper de Gradle~~ y ~~versiones sin compilar~~**: RESUELTOS en
  R5 — el repo incluye el wrapper 8.14.3 y el proyecto compila
  (assembleDebug + 18/18 tests; ver addendum R5 de AUDITORIA-OPENDEX.md).
  La deuda viva ahora es solo el smoke test en dispositivo.
- **PROOT_LD_PRELOAD**: la inyección del shim depende de que proot siga
  soportando esa variable (verificada en proot v5.4.0). Si una versión
  futura la retirara, el guest funcionaría pero SIN la mitigación de
  abstract sockets — el job de CI no puede detectarlo; revisar en cada
  bump de proot.
- **ARM64 only (v0.2.0)**: sin soporte de dispositivos 32-bit ni
  emuladores x86 (el rootfs y proot son aarch64).

## 7. Checklist de seguridad obligatorio (para cada cambio futuro)

- [ ] Todo método AIDL nuevo empieza con `enforce()`.
- [ ] Todo verbo nuevo valida sus args con regex/allowlist y construye argv.
- [ ] Ningún `sh -c`, ninguna concatenación de comandos.
- [ ] Ningún socket abstracto; todo socket de ruta con SO_PEERCRED si acepta
      conexiones cruzadas.
- [ ] Todo bind TCP a 127.0.0.1.
- [ ] overlay_display_devices: solo la spec propia; finally en onDestroy.
- [ ] Ningún permiso se concede sin diálogo con Decline que revierte.
- [ ] Ningún secreto en logs; nombres de log en ALLOWED_LOGS.
- [ ] Descargas: HTTPS + hash verificado (SHA256SUMS oficial o pin propio).
- [ ] proot: exec, jamás link. Shizuku: runtime, jamás empaquetado.
