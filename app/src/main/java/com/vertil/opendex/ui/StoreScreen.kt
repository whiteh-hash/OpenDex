// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
package com.vertil.opendex.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vertil.opendex.container.AptStore
import com.vertil.opendex.shell.Session
import kotlinx.coroutines.delay

/**
 * Store APT: catálogo curado + búsqueda por packageId, con progreso
 * reflejado desde la cola de apt.log.
 */
@Composable
fun StoreScreen(containerId: String, session: Session) {
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }

    // Refresco del log de apt mientras hay operación en curso.
    LaunchedEffect(busy) {
        while (busy) {
            progress = runCatching {
                AptStore.progress(session, containerId)
            }.getOrDefault("")
            delay(1_000)
        }
    }

    val visible = AptStore.CATALOG.filter {
        query.isBlank() || it.first.contains(query, ignoreCase = true)
    }

    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Store APT — $containerId")
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Buscar paquete o instalar por id") },
            modifier = Modifier.fillMaxWidth(),
        )
        if (busy) Text("…$progress", maxLines = 6)

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visible) { (pkg, desc) ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(10.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(pkg)
                            Text(desc)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    busy = true
                                    Thread {
                                        val rc = AptStore.remove(session, containerId, pkg)
                                        busy = false
                                        if (rc != 0) progress = "remove rc=$rc"
                                    }.start()
                                },
                            ) { Text("Quitar") }
                            Button(
                                enabled = !busy,
                                onClick = {
                                    busy = true
                                    Thread {
                                        val rc = AptStore.install(session, containerId, pkg)
                                        busy = false
                                        if (rc != 0) progress = "install rc=$rc"
                                    }.start()
                                },
                            ) { Text("Instalar") }
                        }
                    }
                }
            }
        }

        // Instalación por id exacto (validado en AptStore y en el servicio).
        Button(
            enabled = !busy && AptStore.isValidPackage(query.trim()),
            onClick = {
                val pkg = query.trim()
                busy = true
                Thread {
                    val rc = AptStore.install(session, containerId, pkg)
                    busy = false
                    if (rc != 0) progress = "install rc=$rc"
                }.start()
            },
        ) { Text("Instalar «${query.trim()}»") }
    }
}
