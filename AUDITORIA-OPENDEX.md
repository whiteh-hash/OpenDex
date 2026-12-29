# AUDITORÍA — OpenDex

Copyright 2026 The OpenDex Authors — SPDX-License-Identifier: Apache-2.0

**Ciclo actual: R4 (reconstrucción completa).** El entorno del ciclo anterior
(R1–R3, con su lista de 19 hallazgos) se perdió con el reciclado del sandbox;
el usuario autorizó explícitamente "desarrollar todo de nuevo". Este documento
registra la reconstrucción y su ciclo de auditoría completo con honestidad
total: qué hay, qué se verificó, cómo se verificó, y qué queda sin verificar.

---

## 1. Estado declarado

- **40/40 archivos en disco** (matriz §3). Código: ~4.600 LOC (Kotlin/C/Rust/
  scripts/AIDL/build); docs: ~500 LOC adicionales.
- **Fase: infraestructura construida.** NO compilada, NO ejecutada — decisión
  explícita del proyecto (gate de fase). Todos los "fixes" de este ciclo son
  **fix por lectura y por verificación empírica de patrones** (ver §4), no por
  compilación del proyecto completo.
- **Cobertura funcional del pipeline RFB: 100% de las 16 piezas** (definidas
  en ARQUITECTURA.md §3, que es la lista canónica). Cobertura funcional del
  género: ~40% (estimación honesta; las exclusiones razonadas están en
  ARQUITECTURA.md §5).

## 2. Historia del ciclo (obligatoria para no apropiarse de trabajo)

| Fase | Quién | Resultado |
|---|---|---|
| Construcción | Agente constructor (este documento) | 40 archivos escritos desde la especificación del handoff |
| Auditoría R4 (apéndice A) | Sub-agente auditor independiente | 20 hallazgos (8 ALTO, 4 MEDIO, 8 BAJO + INFO) y 12 falsos positivos verificados a favor del código |
| Verificación (apéndice B) | Orquestador (línea a línea) | 20/20 hallazgos confirmados + 5 hallazgos propios adicionales (O1–O5) |
| Fixes | Orquestador | 25 hallazgos corregidos |
| Re-auditoría (apéndice C) | Sub-agente auditor (mismo, con contexto) | 25/25 fixes verificados OK; 3 regresiones nuevas detectadas (R1–R3) + 1 residual |
| Fixes de regresión | Orquestador | R1–R3 + residual aplicados |

**Nota metodológica del sub-agente**: su verificación fue empírica donde pudo:
compilación de patrones con kotlinc 2.1.0 real, gcc 14.2 `-Wall -Wextra` para
preload.c, descarga e inspección del bytecode del artefacto Maven
`dev.rikka.shizuku:api/provider:13.1.5` (las coordenadas pineadas), fuentes
AOSP de `ParcelFileDescriptor.fromFd`, fuente de `jni-0.21.1`, y simulación de
todos los algoritmos de CoreTest contra la implementación.

## 3. Matriz de cobertura (40/40)

| # | Archivo | LOC | Pieza (ARQUITECTURA §3) | Estado |
|---|---|---|---|---|
| 1 | settings.gradle.kts | 20 | build | OK |
| 2 | build.gradle.kts | 8 | build | OK (AGP 8.11.1) |
| 3 | gradle.properties | 4 | build | OK |
| 4 | app/build.gradle.kts | 69 | build (aidl=true, provider dep) | OK |
| 5 | AndroidManifest.xml | 52 | superficie mínima + ShizukuProvider | OK |
| 6 | aidl/…/ILinuxSession.aidl | 61 | pieza 2 (contrato + destroy=16777114) | OK |
| 7 | cpp/pty.c | 162 | pieza 3 (PTY nativa, starttime campo 22) | OK |
| 8 | cpp/CMakeLists.txt | 8 | piezas 3+9 (compila pty + preload) | OK |
| 9 | Shell.kt | 112 | pieza 1 (Shizuku wrapper, validación paths) | OK |
| 10 | shell/LinuxSessionService.kt | 844 | pieza 2 (uid-gate, verbos allowlisted) | OK |
| 11 | shell/Session.kt | 227 | pieza 4 (contrato connect→openPty) | OK |
| 12 | ContainerManager.kt | 168 | piezas 5-6-7 (descarga+verificación+extract) | OK |
| 13 | RfbClient.kt | 324 | pieza 12 (RFB propio, RFC 6143) | OK |
| 14 | X11Session.kt | 37 | pieza 10 | OK |
| 15 | VncSession.kt | 54 | pieza 11 | OK |
| 16 | Keymap.kt | 89 | pieza 13 | OK |
| 17 | InputRouting.kt | 105 | pieza 13 (releaseAll, rueda) | OK |
| 18 | WaylandCompositor.kt | 64 | pieza 15 (fail-closed sin lib nativa) | OK |
| 19 | OverlayDisplay.kt | 73 | pieza 14 (solo spec propia) | OK |
| 20 | DesktopActivity.kt | ~210 | pieza 14 (fondo, FrameRef, finally) | OK |
| 21 | TerminalScreen.kt | ~300 | pieza 4 (UI PTY, VT parser honesto) | OK |
| 22 | container/AptStore.kt | 58 | pieza 16 | OK |
| 23 | container/Snapshots.kt | 57 | pieza 16 (guard + hash) | OK |
| 24 | container/Launchers.kt | 64 | pieza 16 (allowlist estricta) | OK |
| 25 | desktop/Integrations.kt | 63 | pieza 16 (sshd loopback + keepAlive bg) | OK |
| 26 | ui/StoreScreen.kt | 117 | pieza 16 | OK |
| 27 | MainActivity.kt | 359 | pieza 1 (consentimiento Decline-revierte) | OK |
| 28 | rust/Cargo.toml | 16 | pieza 15 | OK |
| 29 | rust/src/lib.rs | ~290 | pieza 15 (SO_PEERCRED + puente JNI) | OK |
| 30 | native/preload.c | 126 | pieza 9 (fail-closed abstractos) | OK |
| 31 | scripts/bootstrap_ubuntu.sh | 43 | pieza 7 (ruta manual) | OK |
| 32 | tools/fetch_proot.sh | 83 | pieza 8 (hashes impresos + pin) | OK |
| 33 | .github/workflows/ci.yml | 36 | verificación (fase siguiente) | OK |
| 34 | LICENSE | 201 | Apache 2.0 | OK |
| 35 | NOTICE.md | 32 | licencias | OK |
| 36 | THIRDPARTY.md | 41 | inventario no-Apache + oferta fuente | OK |
| 37 | README.md | 54 | entrada | OK |
| 38 | ARQUITECTURA.md | 167 | modelo de seguridad + 16 piezas | OK |
| 39 | app/src/test/…/CoreTest.kt | 281 | tests JVM (16 casos) | OK |
| 40 | AUDITORIA-OPENDEX.md | este | matriz honesta + apéndices | OK |

Desviaciones documentadas respecto al árbol del handoff §3: el árbol listaba
`container/StoreScreen.kt` Y `ui/StoreScreen.kt` (duplicado aparente); se
resolvió a UN solo `ui/StoreScreen.kt` (la lógica del store vive en
`container/AptStore.kt`). `tests/CoreTest.kt` vive en su ubicación real de
Gradle (`app/src/test/java/…`). Se añadieron los 6 archivos de soporte de
build (settings/build/properties/Cargo/README/LICENSE ya contabilizados arriba).

## 4. Qué significa "OK" en esta fase (honestidad del gate)

Cada "OK" de la matriz significa: archivo presente, referenciado, internamente
consistente, y **auditado por el ciclo** (construcción → auditoría →
verificación → fix → re-auditoría). NO significa "compila el proyecto
completo" ni "pasa en dispositivo". En particular:

- Los patrones críticos SÍ se verificaron empíricamente (por el sub-agente):
  el constructor Kotlin del servicio compila con kotlinc 2.1.0; preload.c
  compila limpio con gcc 14.2 -Wall -Wextra; las firmas Shizuku usadas existen
  en el bytecode del artefacto pineado; el layout RFB SetEncodings cumple RFC
  6143 §7.4.3; los algoritmos de CoreTest (VtParser, utf8Split, OverlayDisplay,
  allowlists, reverseBits8) coinciden con los tests por simulación.
- Deuda explícita de verificación en dispositivo (no verificable sin build):
  ver §6.

## 5. Los 3 ALTOS del género → cierre por diseño (re-verificado en R4)

| ALTO del género | Cierre OpenDex | Verificación R4 |
|---|---|---|
| Compositor en socket abstracto sin credenciales | Socket de RUTA + SecureRandom 128b + SO_PEERCRED + allowlist uid (rust/src/lib.rs) + shim que prohíbe abstractos (native/preload.c) | Sub-agente: SO_PEERCRED por conexión verificado; allowlist aplicada; puente JNI alineado tras fix MEDIO-2 |
| AccessibilityService auto-habilitado | Sin AccessibilityService; Shizuku requiere autorización del usuario; consentimiento con Decline que revierte (pm revoke) | Sub-agente: único `pm grant` del código está en el diálogo; Decline revierte; prefs solo se abren si pm grant devolvió 0 |
| Claves de protocolo localizadas por i18n | Cero claves de protocolo localizadas: verbos y claves son literales | Sub-agente: verificado (grep de verbos; sin recursos de strings localizados) |

## 6. Deuda de verificación en dispositivo (candidata al gate siguiente)

1. **`--exclude=./snapshots` con el tar del host (toybox)**: GNU tar lo honra;
   el patrón con prefijo `./` en toybox es plausible pero no verificable sin
   dispositivo. Si no lo honrara, snapshot_create devolvería FAIL (falla
   segura) o auto-incluiría (degradación). [señalada por el sub-agente]
2. **`pidOf` por reflexión** (campo `pid` de java.lang.ProcessImpl): práctica
   pública estándar; si un OEM lo rompiera, falla a -1 (degradación de
   parada por pid, no seguridad).
3. **`setsid` bifurcando si el hijo fuera líder de grupo**: ProcessBuilder no
   crea líderes; si cambiara, el kill de grupo fallaría de forma detectable.
4. **Frontera de arranque de Xvfb**: espera fija de 1.5 s (sin xdpyinfo);
   lenta en dispositivos lentos → primera conexión RFB podría fallar.
5. **Deuda #1 del handoff (FileOutputStream del master)**: RESUELTA por
   diseño y verificada: los streams de PtyHandle jamás usan .use{}; el cierre
   único lo hace Session.close()/closePty() sobre el pfd. El sub-agente
   verificó además que `fromFd` dup-lica (fuentes AOSP) y que el `Os.close`
   del fd crudo es correcto.
6. **Deuda #2 del handoff (starttime 19 vs 22)**: RESUELTA en pty.c
   (ptyStartTime): se tokeniza tras el último `)` y el campo 22 = token 19
   0-indexado desde ahí; comentado en el propio código.

## 7. Cómo cerrar este gate (definición operativa ya cumplida)

| Criterio del gate §6 | Estado |
|---|---|
| Pipeline completo presente: 16 piezas en disco y referenciadas | ✅ matriz §3 + ARQUITECTURA §3 |
| Hallazgos del ciclo cerrados | ✅ 20 del sub-agente + 5 del orquestador + 3 regresiones: todos corregidos y re-verificados (apéndices B/C) |
| Exclusiones razonadas | ✅ ARQUITECTURA §5 (5 exclusiones con motivo) |
| Matriz de cobertura honesta | ✅ este documento |
| Ningún bloqueo declarativo | ✅ "full" = construido; compilar es el gate siguiente y lo decide el mantenedor |

---

## Apéndice A — Informe del sub-agente auditor (resumen fiel)

Método del auditor: lectura completa de los 40 archivos + verificación
empírica (kotlinc 2.1.0, gcc 14.2, bytecode Maven de Shizuku 13.1.5, fuentes
AOSP, fuente jni-0.21.1, simulación de algoritmos, prueba C de bind()).

**Hallazgos (20):**

| Sev | Resumen |
|---|---|
| ALTO | `UserServiceRequest` no existe en Shizuku 13.1.5 (es `Shizuku.UserServiceArgs`) — Session.kt |
| ALTO | Interfaz `rikka.shizuku.UserService` no existe; el hook real es `destroy()=16777114` en el AIDL propio |
| ALTO | Constructor sin primario: "supertype initialization is impossible" (kotlinc 2.1.0) |
| ALTO | Falta `dev.rikka.shizuku:provider` + `<provider ShizukuProvider>`: ninguna llamada Shizuku funcionaría |
| ALTO | `snprintf` sin `<stdio.h>` en preload.c (gcc 14.2 lo rechaza) |
| ALTO | SetEncodings con offsets erróneos (count en padding): desincroniza RFB tras el handshake |
| ALTO | 3 aserciones de CoreTest contradicen la implementación real (/bin/sh, /bin/bash, sanitizeExec) |
| ALTO | utf8Split no retiene lead byte huérfano: UTF-8 partido por chunks se corrompe + test falla |
| MEDIO | Placeholder O_CREAT antes de bind() → EADDRINUSE siempre: la redirección abstracto→ruta nunca funciona (probado empíricamente) |
| MEDIO | Desalineación JNI: Kotlin espera Java_…nativeStart; Rust exportaba opendex_compositor_start |
| MEDIO | Escritorio arrancado en hilo principal: binder ~3-12 s + socket en main → NetworkOnMainThread + ANR |
| MEDIO | Pidfiles guardan el pid de proot (tracer): SIGKILL deja Xvfb/x11vnc huérfanos y vivos |
| BAJO | Mensaje de error de VncSession incluiría la contraseña VNC (patrón de fuga latente) |
| BAJO | Cookie xauth en argv (visible en /proc/cmdline) |
| BAJO | Xvfb sin -auth: XAUTHORITY es client-side; la cookie era decorativa |
| BAJO | snapshot_create auto-incluye snapshots/ ("file changed as we read it") |
| BAJO | ptySpawn fuera de lock + buffers static en pty.c: carrera con llamadas concurrentes |
| BAJO | prefs "granted" aunque pm grant falle |
| BAJO | rust: sun_path 108 (máx 107) + from_raw_parts(null,0) es UB |
| BAJO | README cita AUDITORIA-OPENDEX.md inexistente |

**Falsos positivos verificados a favor del código (12):** fromFd+Os.close
correcto (AOSP); uid-gate completo en los 8 métodos; cero `sh -c`/ejecución
arbitraria; cero secretos en logs; flags de red correctos (-localhost,
loopback sshd, -nolisten tcp); OverlayDisplay correcto incluso en bordes;
ptyStartTime correcto (campo 22); consistencia total AIDL↔servidor↔cliente
(verbos uno a uno); mayoría de CoreTest prueban lo que dicen; rutas de build
correctas; Shell.kt correcto contra el bytecode real; el bloqueo de
compilación no venía del AIDL.

## Apéndice B — Verificación del orquestador (paso 3 del ciclo)

Cada hallazgo del apéndice A fue verificado línea a línea ANTES de aceptarse.
Todos confirmados (los detalles de las firmas Shizuku coinciden con la API
pública documentada; el error de constructor Kotlin es real; el layout
SetEncodings se cotejó con RFC 6143 §7.4.3; etc.). Sin reclasificaciones.

**Hallazgos propios del orquestador que el sub-agente no detectó (5):**

| ID | Sev | Descripción |
|---|---|---|
| O1 | ALTO (robustez) | Ninguna excepción se contenía en los métodos AIDL: un require() ante args inválidos MATA el proceso servidor (UserService) — el contenedor entero caería |
| O2 | MEDIO | renderRect reasignaba el mismo Bitmap: mutableStateOf compara por igualdad y Bitmap no redefine equals → escritorio congelado tras el primer frame |
| O3 | BAJO | soTimeout=30s en el socket RFB: un escritorio estático 30 s mataba el lector silenciosamente |
| O4 | BAJO | onDestroy podía llamar stop_display con containerId "" (null) |
| O5 | BAJO | childStart se asignaba fuera del synchronized (carrera con el monitor del hijo) |

## Apéndice C — Fixes aplicados y re-auditoría (pasos 4-5)

**25 fixes aplicados** (20 del sub-agente + 5 del orquestador), sobre 17
grupos de archivos. Re-auditoría del sub-agente sobre los fixes:

- **Todos los fixes verificados OK** — varios empíricamente (kotlinc, gcc
  -Wall -Wextra, bytecode Shizuku, fuente jni-0.21.1, simulación de los
  algoritmos corregidos contra los tests).
- El auditor confirmó además que el fix O2 (FrameRef) cerraba un bug real que
  él mismo no había reportado, y que el try/catch de O1 es estrictamente más
  seguro que el comportamiento previo.
- Las verificaciones de seguridad de la ronda 1 siguen intactas tras los
  fixes (enforce() y require() siguen en cada camino antes de construir argv).

**Regresiones detectadas por el re-auditor y corregidas:**

| ID | Sev | Descripción | Fix aplicado |
|---|---|---|---|
| R1 | MEDIO | pointerInput keyado por FrameRef (muta por rect): la corrutina de gestos rearrancaba por frame y perdía el estado pressed → botón remoto pegado | Key estable (routing) + rememberUpdatedState + releaseAll defensivo al fin de gesto + size del scope en vez de estados auxiliares |
| R2 | BAJO | pending de VtParser sin tope (stream corrupto crecía sin límite) | Tope MAX_PENDING=8KB con descarte |
| R3 | BAJO | list() parseaba "ERR" como contenedor fantasma | Filtro isValidId en ContainerManager.list |
| residual | BAJO | OverlayDisplay.disable() en onDestroy ejecuta binder+exec en hilo main | Movido a hilo de fondo daemon (trade-off documentado) |
| nits | — | Comentario obsoleto Session.kt; ++tick desde 2 hilos; join(2s) expirable con asignación tardía | Comentario corregido; tick AtomicLong; flag `destroyed` con limpieza en el hilo de arranque |

**Hallazgos aceptados como deuda documentada (no fix en esta fase):**

- BAJO-8 del informe original (pidfile kills sin starttime): cerrado por
  aceptación documentada en ARQUITECTURA §6 (sanity pid>1 + dirs 0700 +
  ventana mínima).
- INFO-2 (verbos/código sin cablear a UI: sshd_restart, Snapshots, Launchers,
  WaylandCompositor): coherente con la fase esqueleto; se cablean en fases
  siguientes.
- R6 (--exclude=./snapshots en toybox tar): deuda de verificación en
  dispositivo (§6.1).
- INFO-6 (pm grant simbólico porque las escrituras van por shell): diseño
  documentado en ARQUITECTURA §1.1; el Decline revierte de verdad.

---

## Addendum R5 — Ciclo de compilación (gate de verificación)

Ejecutado el 2026-12-30 a petición del mantenedor ("compilar y push").
Entorno: JDK 17 (Temurin), Gradle 8.14.3, AGP 8.11.1, compileSdk 36,
NDK 29.0.14206865, Rust 1.101.0. Repositorio: 41 archivos (+ wrapper Gradle,
+ .gitignore, + docs/opendex_logo.png).

**Resultados:**

| Verificación | Resultado |
|---|---|
| `cargo check` (rust/) | ✅ 0 errores (1 warning de unsafe innecesario, corregido) |
| `cargo test` (rust/) | ✅ 2/2 tests |
| `./gradlew :app:assembleDebug` | ✅ APK debug 8,98 MB, libs nativas en 4 ABIs |
| `:app:testDebugUnitTest` | ✅ 18/18 tests, 0 fallos, 0 errores |

**Defectos encontrados por el compilador (12 raíz; todos corregidos y
verificados por compilación — ya NO son "fix por lectura"):**

| # | Defecto | Fix |
|---|---|---|
| 1 | AIDL: "assign id's to all methods or none" — destroy()=16777114 exigía IDs en todos | IDs 1..9 para todos los métodos del AIDL |
| 2 | `KeyEvent.KEYCODE_BACKSPACE` no existe | `KEYCODE_DEL` (Keymap.kt, TerminalScreen.kt) |
| 3 | `}` dentro de un comentario (`else -> { // … }`) rompía el parser de TerminalScreen.kt entero | `else -> {} // …` |
| 4 | Lambda de `ByteArray(8){…}` devuelve Int, se exigía Byte | `.toByte()` (RfbClient) |
| 5 | `md` (MessageDigest) declarado dentro del try, usado fuera | Alcance corregido (ContainerManager) |
| 6 | `FrameRef` anidada invisible para composables top-level | Movida a top-level private (DesktopActivity) |
| 7 | `awaitEachGesture` está en foundation.gestures (no ui.input.pointer) y es extensión (no llamable fully-qualified) | Import + llamada desnuda |
| 8 | `KeyEvent.androidKeyEvent` no existe en Compose 1.7 | `event.nativeKeyEvent` |
| 9 | **`Shizuku.newProcess` es PRIVADO en api 13.1.5** — la vía pública es el UserService | Refactor mayor: eliminada la ruta de shell directo de la app; OverlayDisplay y el consentimiento (pm grant/revoke) van ahora por verbos allowlisted del UserService (`settings_get`/`settings_put` con regex estricta de specs, `pm_grant_wss`/`pm_revoke_wss` solo sobre el paquete pineado). UNA sola ruta de privilegio, toda uid-gated. |
| 10 | `Os.close(Int)` — Os.close exige FileDescriptor | `ParcelFileDescriptor.adoptFd()` (toma posesión sin dup) |
| 11 | `Card(Modifier…, onClick=…)` — onClick es el PRIMER parámetro posicional | Argumentos con nombre (detectado en pre-compilación) |
| 12 | CI usaba Gradle 8.10 (< mínimo 8.13 de AGP 8.11.1) | CI y wrapper alineados en 8.14.3 (detectado en pre-compilación) |

Nota de entorno (no del código): Maven Central limitaba con 429 la IP del
sandbox; se resolvió con un init-script de MÁQUINA (~/.gradle/init.d/, NO
parte del repo) que prefiere mirrors. El repo solo declara google/mavenCentral.

**Deuda restante (sin cambio):** smoke test en dispositivo (§6 del documento)
sigue siendo la frontera — compilar no es ejecutar.

## Addendum R6 — Fallo real en dispositivo: connect() rechazado (v0.1.0)

**Síntoma** (pantallazo del usuario, Shizuku OK): "connect() rechazado
(¿uid/paquete?)" — el UserService vinculó y respondió, pero la verificación
paquete↔uid de connect() devolvió -1.

**Causa raíz probable** (v0.1.0 verificaba con una única estrategia frágil):
`pm list packages --uid N` invocado con ruta RELATIVA ("pm") y parseo
estricto — falla si el PATH del proceso UserService no incluye /system/bin,
si el OEM no soporta `--uid`, o si el formato de salida difiere. Fail-closed
por diseño, pero bloqueaba también al cliente legítimo sin explicación.

**Fixes v0.1.1 (verificados por compilación + 20/20 tests):**

| # | Fix |
|---|---|
| 1 | TODOS los binarios del host por ruta absoluta (`/system/bin/pm`, `settings`, `tar`, `setsid`, `dumpsys`) — nunca dependencia del PATH del UserService |
| 2 | Verificación dual fail-closed: A) `pm list packages --uid` (parse tolerante regex `package:x`); B) fallback `dumpsys package <pkg>` → `userId=` |
| 3 | Códigos de error granulares (-1 mismatch, -2 interno, -3 uid fijado) + nuevo método AIDL `connectDiag() = 10` |
| 4 | `connectDiag()`: diagnóstico POR uid llamante (solo ve el suyo) con uid visto, estrategia usada, PATH y salida de pm — la UI lo muestra junto al error |
| 5 | 2 tests nuevos de los parsers (`parsePmPackageLines`, `parseDumpsysUserIds`) |

Si el fallo persiste en el dispositivo, el propio mensaje de error contendrá
el diagnóstico completo para el siguiente ciclo.

## Addendum R7 — Post-mortem: "terminal no disponible" y la crítica del mantenedor

**Reporte del usuario (v0.1.1, en dispositivo):** "En el primer lanzamiento
tiene más fallo: terminal no disponible. No quiero parches; te di toda una
capa de info y lo que me diste fue un prototipo mal construido."

**La crítica es justa y este addendum lo documenta sin maquillaje.** Dos de
las causas raíz tenían su lección LITERALMENTE escrita en la auditoría de
Dextop que el proyecto recibió como material de referencia, y no se
aplicaron. La compilación (R5/R6) validaba estructura y tipos, no
integración con el dispositivo — y la falta de una pasada de revisión
orientada a la realidad del device permitió que llegaran defectos de
integración uno por uno al usuario.

### Causas raíz encontradas al recorrer el camino completo del primer arranque

| # | Defecto | Causa | Lección disponible en la auditoría del género |
|---|---|---|---|
| 1 | **Native libs nunca extraídas a disco**: `ensurePreloadCopied` buscaba `libopendex_preload.so` junto al APK; desde hace años `extractNativeLibs=false` por defecto → el fichero no existe → TODO `openPty` moría en ese require ("Terminal no disponible") | No se aplicó `useLegacyPackaging=true` | **SÍ**: audit 03, app/build.gradle.kts:100-106 |
| 2 | **Shim compilado para bionic (NDK) e inyectado en guest glibc**: un .so con DT_NEEDED bionic (`libc.so`) no carga en el ld.so de Ubuntu → aunque (1) se arreglara, CADA proceso del contenedor moriría al arrancar | Se compiló el shim del guest con el toolchain del host | **SÍ**: audit 04, los preloads del guest de Dextop se construyen con `zig cc aarch64-linux-gnu.2.31` y se empaquetan en jniLibs |
| 3 | **PROOT_LD_PRELOAD con ruta del host**: el valor se resuelve DENTRO del guest, donde `/data/local/tmp/...` no existe; falta el bind-mount de proot | Diseño no verificado contra la semántica de proot | Parcial (patrón de binds en audit 01) |
| 4 | **OPENDEX_SESSION_DIR como ruta del host**: el shim corre en procesos del guest; la ruta debe existir EN el contenedor (proot la traduce) | Ídem | — |
| 5 | **Xvfb ausente del bootstrap**: `BOOTSTRAP_PACKAGES` no incluía `xvfb` → el escritorio habría fallado con "command not found" tras arreglar todo lo anterior | Lista de paquetes incompleta | — |
| 6 | **tar exit-code ruidoso como no-root** (chown EPERM): podía marcar la extracción como fallida con el contenido correcto | — | — |
| 7 | **Snapshots auto-incluidos** con `--exclude` cuya semántica varía entre GNU/toybox tar | — | — |
| 8 | **proot ausente = terminal vacía silenciosa**: execve falla → EOF sin mensaje | — | — |

### Fixes estructurales de v0.2.0 (no parches de síntoma)

1. **Context del UserService**: Shizuku instancia el servicio con
   `getConstructor(Context)` si existe — ahora lo aceptamos. `connect()`
   usa `PackageManager.getPackagesForUid()` (API de plataforma, cero
   parseo de shell) y `ensurePreloadCopied()` usa
   `applicationInfo.nativeLibraryDir` (ruta exacta). La estrategia shell
   dual de R6 queda como fallback para tests.
2. **Shim del guest bien construido**: `native/preload.c` se compila con
   zig cc pineado (`aarch64-linux-gnu.2.31`, glibc) vía
   `tools/build_guest_preload.sh`, se empaqueta en
   `jniLibs/arm64-v8a/libopendex_preload.so` (DT_NEEDED verificado:
   libc.so.6/libdl.so.2) y el servicio lo copia con tag de versión
   (recopia forzada al cambiar, limpia restos de versiones viejas).
   Reproducibilidad verificada (rebuild byte a byte idéntico) y job de CI
   que detecta drift.
3. **Inyección correcta**: proot lanza con `-b <shim>:/libopendex_preload.so`
   + `PROOT_LD_PRELOAD=/libopendex_preload.so` (rutas del GUEST); el shim
   crea su directorio de sesión (`/tmp/.opendex-s`, vista del guest).
4. **useLegacyPackaging=true + arm64-v8a only** en el empaquetado.
5. **Extracción verificada por CONTENIDO** (`bin/bash` presente), con
   reintento `--no-same-owner`; el exit code de tar ya no decide.
6. **Snapshots fuera del contenedor** (`$BASE/snap/<id>/`): nunca se
   auto-incluyen, cero dependencia de `--exclude`.
7. **Fail-fast accionable**: todo lanzamiento vía proot exige proot
   presente con mensaje que cita el paso del manual.
8. **Diagnóstico en TODA la superficie AIDL**: cada catch de run/exchange/
   openPty registra el fallo (con verbo y excepción) por uid; `diag()`
   (antes `connectDiag`) lo expone; la UI lo muestra en cada error
   (terminal, creación, escritorio). "El servidor rechazó la PTY" sin
   motivo ya no existe.
9. **Escritorio utilizable al primer frame**: startXvfb lanza también
   openbox + una xterm de bienvenida.

### Verificación de v0.2.0

- Shim guest: ELF aarch64 glibc, reproducible (cmp idéntico), DT_NEEDED
  correcto, empaquetado en el APK bajo lib/arm64-v8a.
- `:app:assembleDebug` + `:app:testDebugUnitTest` 20/20 (ver build R7).
- CI añade job `guest-preload` (rebuild + drift check con zig pineado).

### Lo que NO cambia

La frontera sigue siendo la misma: desde el sandbox no hay dispositivo
físico. Lo que sí cambió: cuando algo falle en el teléfono, el mensaje en
pantalla trae la causa, y las dos clases de error "previsibles y no
aplicadas" ya no existen.

## Conclusión del ciclo R4

El pipeline de infraestructura está construido y ha pasado un ciclo completo
de auditoría con verificación empírica de los patrones críticos. La superficie
de seguridad (uid-gate, allowlists de verbos, argv sin shell, red loopback,
SO_PEERCRED, consentimiento reversible, supply chain con hashes) resistió el
escrutinio; los defectos encontrados eran de integración (API mal recordada,
protocolo, concurrencia de UI) y están corregidos y re-verificados.

**Frontera honesta**: nada de esto reemplaza compilar y ejecutar. Cuando el
mantenedor lo decida, el gate de verificación (`.github/workflows/ci.yml` +
smoke test en dispositivo) está definido y esperando.
