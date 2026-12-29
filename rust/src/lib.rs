// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
//! Compositor Wayland de OpenDex — esqueleto de fase 3.
//!
//! Lo que este esqueleto YA implementa (la columna vertebral de seguridad,
//! que era el punto de la fase):
//!
//! * Socket de RUTA (jamás abstracto) con nombre elegido por el llamador
//!   (el lado Kotlin genera 128 bits de SecureRandom) y directorio padre
//!   con permisos 0700.
//! * Autenticación de cada conexión con `SO_PEERCRED` y allowlist de uids:
//!   las conexiones cuyo uid no esté en la lista se cierran de inmediato.
//!   (Lección del ALTO #1 de la auditoría del género: nunca servir un
//!   compositor en un socket sin verificar la identidad del par.)
//! * Sin ninguna otra superficie: no acepta entrada de clientes más allá
//!   del apretón de manos de versión.
//!
//! Lo que queda para fases siguientes (documentado, no oculto): wl_shm,
//! xdg-shell, input, región de daño, salida por AHardwareBuffer.

use std::ffi::CStr;
use std::ffi::CString;
use std::os::unix::io::RawFd;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::thread;

static RUNNING: AtomicBool = AtomicBool::new(false);
static SHUTDOWN_FDS: Mutex<Vec<RawFd>> = Mutex::new(Vec::new());

/// ¿Está el uid en la allowlist? (fun pura, testeada abajo)
pub fn uid_allowed(allow: &[u32], uid: u32) -> bool {
    allow.contains(&uid)
}

/// Validación del path del socket (fun pura, testeada abajo):
/// absoluto, sin `..`, longitud acotada. sun_path son 108 bytes INCLUYENDO
/// el NUL terminal, así que el máximo válido es 107.
pub fn valid_socket_path(path: &str) -> bool {
    if !path.starts_with('/') {
        return false;
    }
    if path.len() > 107 {
        return false;
    }
    if path.split('/').any(|c| c == ".." || c.contains('\0')) {
        return false;
    }
    true
}

/// Lee las credenciales del par (SO_PEERCRED). Devuelve None si falla.
fn peer_uid(fd: RawFd) -> Option<u32> {
    let mut cred: libc::ucred = libc::ucred {
        pid: 0,
        uid: 0,
        gid: 0,
    };
    let mut len = std::mem::size_of::<libc::ucred>() as libc::socklen_t;
    let rc = unsafe {
        libc::getsockopt(
            fd,
            libc::SOL_SOCKET,
            libc::SO_PEERCRED,
            &mut cred as *mut _ as *mut libc::c_void,
            &mut len,
        )
    };
    if rc != 0 {
        return None;
    }
    Some(cred.uid)
}

/// Apertura del socket de ruta con permisos restrictivos.
fn listen(path: &str) -> Option<RawFd> {
    use std::os::unix::net::UnixListener;
    // Retirar un socket huérfano anterior (del mismo llamador).
    let _ = std::fs::remove_file(path);
    let listener = UnixListener::bind(path).ok()?;
    let fd = listener.into_raw_fd_ext();
    // chmod 0700: solo el dueño conecta. La defensa REAL es SO_PEERCRED.
    if let Ok(cpath) = CString::new(path) {
        unsafe {
            libc::chmod(cpath.as_ptr(), 0o700);
        }
    }
    Some(fd)
}

/// Rasgo mínimo para extraer el fd crudo del listener.
trait IntoRawFdExt {
    fn into_raw_fd_ext(self) -> RawFd;
}

impl IntoRawFdExt for std::os::unix::net::UnixListener {
    fn into_raw_fd_ext(self) -> RawFd {
        use std::os::unix::io::IntoRawFd;
        self.into_raw_fd()
    }
}

/// Atiende UNA conexión autenticada (esqueleto: versión y cierre).
fn handle_client(fd: RawFd) {
    // Protocolo mínimo: 1 byte de versión. Los clientes de fases siguientes
    // negocian aquí; cualquier cliente no autenticado nunca llega a este punto.
    let version: u8 = 1;
    unsafe {
        libc::send(fd, &version as *const u8 as *const libc::c_void, 1, 0);
    }
    unsafe {
        libc::close(fd);
    }
}

/// Punto de entrada JNI-llamable desde WaylandCompositor.kt.
///
/// Devuelve 0 si el compositor arrancó; negativo en caso de error.
/// `socket_path` debe ser un path absoluto (el llamador genera el nombre
/// aleatorio de 128 bits); `allow_uids` es la allowlist de uids clientes.
#[no_mangle]
pub extern "C" fn opendex_compositor_start(
    socket_path: *const libc::c_char,
    allow_uids: *const u32,
    allow_len: usize,
) -> libc::c_int {
    if socket_path.is_null() {
        return -1;
    }
    let path = unsafe { CStr::from_ptr(socket_path) }
        .to_string_lossy()
        .into_owned();
    if !valid_socket_path(&path) {
        return -2;
    }
    if RUNNING.load(Ordering::SeqCst) {
        return -3;
    }
    // Nunca construir un slice sobre puntero nulo (aunque len sea 0).
    let allow: Vec<u32> = if allow_len > 0 && !allow_uids.is_null() {
        unsafe { std::slice::from_raw_parts(allow_uids, allow_len).to_vec() }
    } else {
        Vec::new()
    };

    let listen_fd = match listen(&path) {
        Some(fd) => fd,
        None => return -4,
    };
    SHUTDOWN_FDS.lock().unwrap().push(listen_fd);
    RUNNING.store(true, Ordering::SeqCst);

    thread::spawn(move || {
        loop {
            if !RUNNING.load(Ordering::SeqCst) {
                break;
            }
            let client = unsafe {
                libc::accept(
                    listen_fd,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                )
            };
            if client < 0 {
                break;
            }
            // LA comprobación de seguridad: uid del par contra la allowlist.
            let uid = match peer_uid(client) {
                Some(u) => u,
                None => {
                    unsafe { libc::close(client) };
                    continue;
                }
            };
            if !uid_allowed(&allow, uid) {
                unsafe { libc::close(client) };
                continue;
            }
            handle_client(client);
        }
        unsafe { libc::close(listen_fd) };
    });
    0
}

/// Detiene el compositor (idempotente).
#[no_mangle]
pub extern "C" fn opendex_compositor_stop() {
    RUNNING.store(false, Ordering::SeqCst);
    if let Ok(mut fds) = SHUTDOWN_FDS.lock() {
        for fd in fds.drain(..) {
            unsafe {
                // shutdown() desbloquea el accept() del hilo.
                libc::shutdown(fd, libc::SHUT_RDWR);
            }
        }
    }
}

// --------------------------------------------------------------- puente JNI
// Los external fun de WaylandCompositor.kt (object com.vertil.opendex)
// resuelven Java_com_vertil_opendex_WaylandCompositor_nativeStart/nativeStop.

use jni::objects::{JClass, JIntArray, JString};
use jni::sys::{jint, jsize};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_com_vertil_opendex_WaylandCompositor_nativeStart(
    mut env: JNIEnv,
    _class: JClass,
    socket_path: JString,
    allow_uids: JIntArray,
) -> jint {
    let path: Option<String> = env
        .get_string(&socket_path)
        .ok()
        .map(|s| s.into());
    let path = match path {
        Some(p) => p,
        None => return -1,
    };

    let len: jsize = env.get_array_length(&allow_uids).unwrap_or(0);
    let mut raw: Vec<jint> = Vec::new();
    if len > 0 {
        raw.resize(len as usize, 0);
        let _ = env.get_int_array_region(&allow_uids, 0, &mut raw);
    }
    let allow: Vec<u32> = raw.iter().map(|&v| v as u32).collect();

    match CString::new(path) {
        Ok(cpath) => opendex_compositor_start(
            cpath.as_ptr(),
            allow.as_ptr(),
            allow.len(),
        ),
        Err(_) => -2,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_vertil_opendex_WaylandCompositor_nativeStop(
    _env: JNIEnv,
    _class: JClass,
) {
    opendex_compositor_stop()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allowlist_de_uids() {
        let allow = [10050u32, 2000u32];
        assert!(uid_allowed(&allow, 10050));
        assert!(uid_allowed(&allow, 2000));
        assert!(!uid_allowed(&allow, 10051));
        assert!(!uid_allowed(&allow, 0));
    }

    #[test]
    fn paths_de_socket() {
        assert!(valid_socket_path("/data/local/tmp/opendex/s/abc/wayland-0"));
        assert!(!valid_socket_path("wayland-0")); // relativo
        assert!(!valid_socket_path("/a/../b")); // escape
        assert!(!valid_socket_path(&"x".repeat(200))); // demasiado largo
        // Frontera: sun_path = 108 bytes CON NUL -> máximo 107 caracteres.
        assert!(valid_socket_path(&format!("/{}", "x".repeat(106))));
        assert!(!valid_socket_path(&format!("/{}", "x".repeat(107))));
    }
}
