// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vertil.opendex.container.AptStore
import com.vertil.opendex.shell.Session
import com.vertil.opendex.ui.StoreScreen

/**
 * Activity principal: estado de Shizuku, creación de contenedores, terminal,
 * store y escritorio.
 *
 * CONSENTIMIENTO (prohibición §4, lección del ALTO #2 del género):
 * el display overlay necesita WRITE_SECURE_SETTINGS. Se pide con un diálogo
 * explícito cuyo Rechazar REVIERTE el permiso (pm revoke) y desactiva la
 * función. Nada se concede sin ese diálogo; no hay auto-grant en ninguna ruta.
 *
 * Endurecimiento de intents: el único componente exportado del APK es esta
 * activity (requisito del launcher) y NO honra ningún intent entrante con
 * extras; solo abre la UI.
 */
class MainActivity : ComponentActivity() {

    /** Sesión UserService compartida (DesktopActivity la lee). */
    private var bound: Session? = null

    private var screen by mutableStateOf(Screen.Home)
    private var shizukuOk by mutableStateOf(false)
    private var sessionState by mutableStateOf("sin sesión")
    private var containers by mutableStateOf<List<ContainerManager.ContainerInfo>>(emptyList())
    private var newContainerId by mutableStateOf("")
    private var operation by mutableStateOf("")
    private var showConsent by mutableStateOf(false)
    private var consentAnswer by mutableStateOf("")
    private var activeContainer by mutableStateOf<String?>(null)

    private val prefs by lazy { getSharedPreferences("opendex_prefs", MODE_PRIVATE) }

    enum class Screen { Home, Terminal, Store }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // El intent entrante se ignora por completo (sin acciones, sin extras).
        setContent {
            when (screen) {
                Screen.Home -> HomeScreen()
                Screen.Terminal -> TerminalHost()
                Screen.Store -> StoreHost()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        shizukuOk = Shell.hasPermission() && Shell.isAlive()
        refreshContainers()
    }

    override fun onDestroy() {
        try {
            bound?.close()
        } finally {
            bound = null
            publishSession(null)
            super.onDestroy()
        }
    }

    // ------------------------------------------------------------ sesión

    private fun ensureSession(onReady: (Session) -> Unit) {
        val b = bound
        if (b != null && (b.state == Session.State.Connected || b.state == Session.State.PtyOpen)) {
            onReady(b)
            return
        }
        if (!shizukuOk) {
            sessionState = "Shizuku sin permiso o caído"
            return
        }
        sessionState = "vinculando UserService…"
        bound?.close()
        bound = Session.bind(
            this,
            onConnected = {
                val s = bound ?: return@bind
                val v = runCatching { s.connect(packageName) }.getOrNull()
                if (v == null || v < 0) {
                    // El porqué real lo sabe el servidor: diag() del propio uid.
                    val diag = runCatching { s.diag() }.getOrDefault("")
                    sessionState = when (v) {
                        -1 -> "connect: el paquete no pertenece al uid llamante"
                        -2 -> "connect: error interno del servicio"
                        -3 -> "connect: sesión ya fijada a otro uid"
                        null -> "connect falló (¿servicio muerto?)"
                        else -> "connect rechazado (código $v)"
                    } + (diag.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                } else {
                    sessionState = "conectado (protocolo $v)"
                    publishSession(s)
                    refreshContainers()
                    onReady(s)
                }
            },
            onBinderDeath = {
                sessionState = "servicio muerto"
                bound = null
            },
        )
    }

    private fun refreshContainers() {
        val b = bound ?: run {
            containers = emptyList(); return
        }
        if (b.state == Session.State.Connected || b.state == Session.State.PtyOpen) {
            containers = runCatching { ContainerManager.list(b) }.getOrDefault(emptyList())
        }
    }

    private fun createContainer(id: String) {
        if (!ContainerManager.isValidId(id)) {
            operation = "id inválido (a-z0-9, máx 16)"
            return
        }
        ensureSession { s ->
            operation = "descargando ubuntu-base…"
            Thread {
                try {
                    val (tarball, sha) = ContainerManager.downloadRootfs(cacheDir)
                    val rc = ContainerManager.create(s, id, tarball, sha) { phase ->
                        operation = phase
                    }
                    operation = if (rc == 0) {
                        "contenedor $id listo"
                    } else {
                        "fallo rc=$rc · " +
                            runCatching { s.diag() }.getOrDefault("").take(220)
                    }
                    refreshContainers()
                } catch (e: Exception) {
                    operation = "error: ${e.message}"
                }
            }.start()
        }
    }

    // ------------------------------------------------------- consentimiento

    private fun requestOverlayConsent() {
        // Solo se pide una vez salvo cambio manual; elRechazar revierte.
        showConsent = true
        consentAnswer = ""
    }

    private fun onConsentAccept() {
        showConsent = false
        // El grant lo ejecuta el UserService (uid shell) vía verbo allowlisted;
        // solo puede tocar el paquete pineado (= esta app).
        ensureSession { s ->
            val rc = s.run("pm_grant_wss", packageName)
            // El gate de prefs SOLO se abre si pm grant tuvo éxito de verdad.
            prefs.edit()
                .putString("secure_settings", if (rc == 0) "granted" else "none")
                .apply()
            consentAnswer = if (rc == 0) "permiso concedido" else "pm grant falló (rc=$rc)"
        }
    }

    private fun onConsentDecline() {
        showConsent = false
        // DECLINE REVIERTE: aunque ya estuviera concedido, se revoca (vía
        // UserService, verbo allowlisted, solo sobre el paquete pineado).
        ensureSession { s ->
            val rc = s.run("pm_revoke_wss", packageName)
            prefs.edit().putString("secure_settings", "declined").apply()
            consentAnswer = "permiso revocado (rc=$rc); overlay desactivado"
        }
    }

    private fun openDesktop(overlay: Boolean) {
        val cid = activeContainer
        if (cid == null) {
            operation = "selecciona un contenedor"
            return
        }
        if (overlay) {
            val state = prefs.getString("secure_settings", "none")
            if (state != "granted") {
                requestOverlayConsent()
                return
            }
        }
        startActivity(
            Intent(this, DesktopActivity::class.java)
                .putExtra("container", cid)
                .putExtra("overlay", overlay),
        )
    }

    // ---------------------------------------------------------------- UI

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    private fun HomeScreen() {
        Column(
            Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("OpenDex")
            Text(if (shizukuOk) "Shizuku: OK" else "Shizuku: sin permiso")
            if (!shizukuOk) {
                Button(onClick = { Shell.requestPermission(1001) }) { Text("Conceder Shizuku") }
            }
            Text(sessionState)
            if (consentAnswer.isNotEmpty()) Text(consentAnswer)

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = newContainerId,
                    onValueChange = { if (it.length <= 16) newContainerId = it.lowercase() },
                    label = { Text("id contenedor") },
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { createContainer(newContainerId.trim()) }) {
                    Text("Crear")
                }
            }
            if (operation.isNotEmpty()) Text(operation)

            containers.forEach { c ->
                Card(
                    onClick = { activeContainer = c.id },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                ) {
                    Row(
                        Modifier.padding(10.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(if (activeContainer == c.id) "▸ ${c.id}" else c.id)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                activeContainer = c.id
                                screen = Screen.Terminal
                            }) { Text("Terminal") }
                            OutlinedButton(onClick = {
                                activeContainer = c.id
                                screen = Screen.Store
                            }) { Text("Store") }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { openDesktop(false) }) { Text("Escritorio") }
                Button(onClick = { openDesktop(true) }) { Text("Escritorio en overlay") }
            }
            OutlinedButton(onClick = { requestOverlayConsent() }) {
                Text("Revisar permiso overlay…")
            }
        }

        if (showConsent) {
            ConsentDialog(
                onAccept = { onConsentAccept() },
                onDecline = { onConsentDecline() },
            )
        }
    }

    @Composable
    private fun ConsentDialog(onAccept: () -> Unit, onDecline: () -> Unit) {
        AlertDialog(
            onDismissRequest = onDecline,
            title = { Text("Permiso WRITE_SECURE_SETTINGS") },
            text = {
                Text(
                    "OpenDex necesita este permiso para crear el display virtual " +
                        "del escritorio (overlay_display_devices).\n\n" +
                        "· Aceptar: se concede vía Shizuku (pm grant).\n" +
                        "· Rechazar: se REVIERTE (pm revoke) y el display overlay " +
                        "queda desactivado. El resto de OpenDex funciona igual.",
                )
            },
            confirmButton = { TextButton(onClick = onAccept) { Text("Aceptar") } },
            dismissButton = { TextButton(onClick = onDecline) { Text("Rechazar") } },
        )
    }

    @Composable
    private fun TerminalHost() {
        val cid = activeContainer
        Column(Modifier.fillMaxSize()) {
            OutlinedButton(onClick = { screen = Screen.Home }) { Text("← Volver") }
            if (cid != null) {
                TerminalHostContent(cid)
            } else {
                Text("sin contenedor activo")
            }
        }
    }

    @Composable
    private fun TerminalHostContent(cid: String) {
        // ensureSession no es composable: se resuelve antes de entrar.
        val s = bound
        if (s != null && (s.state == Session.State.Connected ||
                s.state == Session.State.PtyOpen)
        ) {
            TerminalScreen(cid, s)
        } else {
            Column {
                Text(sessionState)
                Button(onClick = {
                    ensureSession { screen = Screen.Terminal }
                }) { Text("Reintentar sesión") }
            }
        }
    }

    @Composable
    private fun StoreHost() {
        val cid = activeContainer
        Column(Modifier.fillMaxSize()) {
            OutlinedButton(onClick = { screen = Screen.Home }) { Text("← Volver") }
            if (cid != null) {
                val s = bound
                if (s != null && (s.state == Session.State.Connected ||
                        s.state == Session.State.PtyOpen)
                ) {
                    StoreScreen(cid, s)
                } else {
                    Text(sessionState)
                }
            } else {
                Text("sin contenedor activo")
            }
        }
    }

    companion object {
        /** Referencia de sesión para DesktopActivity (mismo proceso). */
        var session: Session? = null
            private set

        /** Actualiza la referencia (lo hace la propia activity al vincular). */
        fun publishSession(s: Session?) {
            session = s
        }
    }
}
