<div align="center">

<img src="docs/opendex_logo.png" alt="OpenDex" width="360"/>

# 🖥️ OpenDex

**Tu teléfono es tu escritorio Linux. De verdad.**

Un escritorio Ubuntu completo corriendo dentro de tu Android — sin root,
sin modificaciones del sistema, sin renunciar a tu batería favorita.

*Kotlin + Compose · Rust · C · Ubuntu 26.04 LTS arm64*

![License](https://img.shields.io/badge/licencia-Apache%202.0-blue)
![Platform](https://img.shields.io/badge/plataforma-Android%2026%2B-green)
![Language](https://img.shields.io/badge/stack-Kotlin%20%7C%20Rust%20%7C%20C-orange)
![Privilege](https://img.shields.io/badge/privilegio-Shizuku%20(consentido)-purple)
![CI](https://github.com/whiteh-hash/OpenDex/actions/workflows/ci.yml/badge.svg)

</div>

---

## ✨ ¿Qué es?

OpenDex descarga un rootfs oficial de **Ubuntu**, lo ejecuta dentro de un
contenedor **proot** con privilegio de shell (vía [Shizuku](https://github.com/RikkaApps/Shizuku),
que **tú** instalas y autorizas), levanta un escritorio **X11 completo** y te
lo sirve en una activity Android — con terminal, store APT, snapshots y
aplicaciones reales de Linux.

```mermaid
flowchart LR
    U([👤 Usuario]) -->|autoriza| S{{Shizuku<br/>uid shell}}
    S -->|bindUserService| SVC[LinuxSessionService<br/>AIDL uid-gated]
    SVC -->|exec| P[/proot GPL-2.0+/]
    P --> C((🧩 Contenedor<br/>Ubuntu 26.04))
    C --> X[Xvfb · -nolisten tcp]
    C --> V[x11vnc · 127.0.0.1]
    X --> V
    V -->|RFB · RFC 6143| APP[📱 OpenDex<br/>Kotlin + Compose]
    APP --> U
```

**Sin AccessibilityService. Sin auto-concesión de permisos. Sin sockets
abstractos sin autenticar.** Cada decisión de seguridad de los proyectos
pioneros del género se estudió y se cerró por diseño (ver
[`ARQUITECTURA.md`](ARQUITECTURA.md)).

## 🧱 Las 16 piezas

| # | Pieza | # | Pieza |
|---|---|---|---|
| 01 | Privilegio Shizuku + consentimiento reversible | 09 | Shim LD_PRELOAD fail-closed |
| 02 | UserService con uid-gate por llamada | 10 | Xvfb sin TCP + xauth 128 bits |
| 03 | PTY nativa (forkpty + exec + TIOCSWINSZ) | 11 | x11vnc en loopback + passwd 0600 |
| 04 | Contrato de sesión connect→openPty | 12 | Cliente RFB propio (RFC 6143) |
| 05 | Gestión de contenedores | 13 | Keymap + enrutado de entrada |
| 06 | Rootfs con SHA256SUMS oficial | 14 | Escritorio + overlay display |
| 07 | Extracción + bootstrap reproducible | 15 | Compositor Wayland (SO_PEERCRED) |
| 08 | proot por exec (nunca enlazado) | 16 | Store APT · snapshots · lanzadores |

## 🗺️ Mapa del repo

```
OpenDex/
├── app/src/main/java/com/vertil/opendex/
│   ├── Shell.kt                 # envoltorio Shizuku, argv puro
│   ├── MainActivity.kt          # UI + consentimiento (Decline revierte)
│   ├── shell/                   # AIDL uid-gated + contrato de sesión
│   ├── RfbClient.kt             # cliente RFB propio (RFC 6143)
│   └── container/ · desktop/    # store, snapshots, lanzadores, sshd
├── app/src/main/cpp/pty.c       # PTY nativa (C)
├── native/preload.c             # shim fail-closed (~100 líneas)
├── rust/                        # compositor Wayland (SO_PEERCRED)
├── scripts/ · tools/            # bootstrap Ubuntu · proot con pin
└── ARQUITECTURA.md              # el documento que manda
```

## 📋 Estado del proyecto

**Fase: infraestructura construida y verificada por compilación.**

- ✅ `cargo check` + `cargo test` — compositor Rust sin errores
- ✅ `./gradlew :app:assembleDebug` — APK compilado (Kotlin + C vía NDK)
- ✅ `:app:testDebugUnitTest` — suite de tests de contrato y algoritmos
- 🚧 Smoke test en dispositivo — siguiente frontera

La matriz de cobertura honesta (40/40 archivos, auditoría con sub-agentes,
verificación empírica y re-auditoría de fixes) está en
[`AUDITORIA-OPENDEX.md`](AUDITORIA-OPENDEX.md).

## 🔐 Modelo de seguridad en 6 líneas

1. **Consentimiento explícito**: cada permiso se pide con diálogo;
   *Rechazar* revierte (no hay auto-grant en ninguna ruta).
2. **El servidor no confía en el cliente**: uid fijado y verificado en
   *cada* llamada Binder.
3. **Cero ejecución arbitraria**: verbos allowlisted, argv array puro,
   jamás `sh -c`.
4. **Red mínima**: x11vnc solo en `127.0.0.1`; sshd solo loopback;
   Xvfb sin TCP.
5. **Supply chain cerrada**: SHA256SUMS oficial de Ubuntu, hash pineado
   para proot.
6. **Fail-closed**: sin el shim de seguridad, el contenedor no arranca.

## 🚀 Construir

```bash
# Requisitos: JDK 17+, Android SDK (platform 36, NDK 29), Rust
./gradlew :app:assembleDebug     # APK
cd rust && cargo test            # tests del compositor
```

El runtime necesita: Shizuku activo + el binario `proot` (obténtalo con
`tools/fetch_proot.sh`, que verifica el hash antes de instalar nada).

## 📄 Licencias

- **OpenDex**: Apache 2.0 (código 100% original).
- **proot** (GPL-2.0+): ejecutado como binario separado, nunca enlazado —
  oferta de fuente en [`THIRDPARTY.md`](THIRDPARTY.md).
- **Shizuku** (Apache 2.0): dependencia de runtime; su APK no se
  redistribuye aquí.

---

<div align="center">

**OpenDex** · 2026 · hecho con ☕ y una manía sana por los sockets sin autenticar

[📘 Manual de uso](MANUAL-DE-USO.md) · [📄 Arquitectura](ARQUITECTURA.md) · [🔍 Auditoría](AUDITORIA-OPENDEX.md) · [⚖️ Licencia](LICENSE)

</div>
