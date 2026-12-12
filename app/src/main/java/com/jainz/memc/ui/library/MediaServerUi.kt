package com.jainz.memc.ui.library

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.jainz.memc.MemcApp
import com.jainz.memc.Routes
import com.jainz.memc.data.db.FolderItem
import com.jainz.memc.data.scan.ScanWorker
import com.jainz.memc.data.server.MediaServer
import com.jainz.memc.ui.components.SectionTitle
import com.jainz.memc.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "Media server" part of the Library: the router's library, its folders and its downloads. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MediaServerSection(nav: NavController, folders: List<FolderItem>) {
    Column { MediaServerCard(nav, folders) }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MediaServerCard(nav: NavController, folders: List<FolderItem>) {
    val g = MemcApp.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val address by g.settings.mediaServer.flow.collectAsStateWithLifecycle()
    val error by g.settings.mediaServerError.flow.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<MediaServer.Info?>(null) }
    var reachable by remember { mutableStateOf(true) }
    var searching by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }

    LaunchedEffect(address) {
        info = null
        while (address.isNotEmpty()) {
            info = MediaServer.probe(address)
            reachable = info != null
            delay(if (info?.scanning == true) 3000 else 15000)
        }
    }

    SectionTitle("Media server", Modifier.padding(top = 12.dp))
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(shape).background(Palette.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (address.isEmpty()) {
            Text("Library on your router", style = MaterialTheme.typography.titleMedium)
            Text(
                "MEMC Media Server runs on an OpenWrt router next to a USB drive: it keeps the library, artwork and " +
                    "watch progress, and downloads with Transmission. This phone just plays.",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !searching, onClick = {
                    searching = true
                    scope.launch {
                        val found = MediaServer.discover(context)
                        searching = false
                        if (found != null) {
                            MediaServer.connect(g, found)
                            ScanWorker.enqueue(context)
                        } else {
                            Toast.makeText(context, "No media server found on this Wi-Fi", Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text(if (searching) "Looking…" else "Find it") }
                OutlinedButton(onClick = { asking = true }) { Text("Enter address") }
            }
        } else {
            val i = info
            Text(i?.name ?: "Media server", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    i == null && !reachable -> "Not reachable at $address (off, or on another network). The library stays here."
                    i == null -> "Connecting to $address…"
                    else -> "${i.movies} films · ${i.shows} shows · ${i.items} files" + if (i.scanning) " · ${i.status}" else ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
            )
            if (i?.scanning == true) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
            val problem = i?.error?.takeIf { it.isNotBlank() } ?: error.takeIf { it.isNotBlank() && reachable }
            if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = Palette.Danger)
            if (i != null && !i.tmdb) {
                Text("Add a TMDB key on the server's settings page for posters and details.", style = MaterialTheme.typography.bodySmall, color = Palette.Accent)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch { MediaServer.rescan(g) }
                    ScanWorker.enqueue(context)
                }) { Text("Sync now") }
                if (i?.transmission == true) OutlinedButton(onClick = { nav.navigate(Routes.TORRENTS) }) { Text("Downloads") }
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("Settings") }
                TextButton(onClick = { asking = true }) { Text("Change") }
            }
        }
    }
    folders.forEach { f ->
        NavRow(
            icon = Icons.Filled.Folder,
            title = f.folder.trimEnd('/').substringAfterLast('/').ifBlank { "Drive" },
            subtitle = "${f.count} videos · ${f.folder}",
            onClick = { nav.navigate(Routes.folder(f.sourceId, f.folder)) },
        )
    }

    if (asking) {
        var text by remember { mutableStateOf(address.removePrefix("http://")) }
        var checking by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Media server address") },
            text = {
                Column {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it; problem = null }, singleLine = true,
                        label = { Text("Router address, e.g. 192.168.8.1") },
                    )
                    problem?.let { Text(it, color = Palette.Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
                }
            },
            confirmButton = {
                TextButton(enabled = !checking && text.isNotBlank(), onClick = {
                    checking = true
                    scope.launch {
                        val base = text.trim().let { if (it.startsWith("http")) it else "http://$it" }
                            .let { if (Regex(""":\d+$""").containsMatchIn(it.substringAfter("://"))) it else "$it:${MediaServer.PORT}" }
                        val ok = MediaServer.probe(base) != null
                        checking = false
                        if (ok) {
                            MediaServer.connect(g, base)
                            ScanWorker.enqueue(context)
                            asking = false
                        } else {
                            problem = "No media server answers at $base"
                        }
                    }
                }) { Text(if (checking) "Checking…" else "Connect") }
            },
            dismissButton = {
                Row {
                    if (address.isNotEmpty()) TextButton(onClick = {
                        scope.launch { MediaServer.forget(g) }
                        asking = false
                    }) { Text("Forget server", color = Palette.Danger) }
                    TextButton(onClick = { asking = false }) { Text("Cancel") }
                }
            },
        )
    }
}

/** Transmission on the router: what is downloading, pause / resume / remove, add a link. */
@Composable
fun TorrentsScreen(nav: NavController) {
    val g = MemcApp.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<MediaServer.Torrent>>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(tick) {
        while (true) {
            runCatching { MediaServer.torrents(g) }
                .onSuccess { (l, err) -> list = l; problem = err }
                .onFailure { problem = "Can't reach the media server: ${it.message}" }
            delay(3000)
        }
    }

    SubScreen("Downloads", "Transmission on the router · finished files join the library", nav) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = link, onValueChange = { link = it }, singleLine = true,
                        label = { Text("Magnet link or .torrent address") }, modifier = Modifier.weight(1f),
                    )
                    TextButton(enabled = link.isNotBlank(), onClick = {
                        scope.launch {
                            runCatching { MediaServer.addTorrent(g, link.trim()) }
                                .onSuccess { link = ""; tick++; Toast.makeText(context, "Added${if (it.isNotBlank()) ": $it" else ""}", Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(context, it.message ?: "Couldn't add", Toast.LENGTH_LONG).show() }
                        }
                    }, modifier = Modifier.padding(start = 6.dp, top = 8.dp)) { Text("Add") }
                }
            }
            problem?.let { p -> item { Text(p, color = Palette.Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) } }
            if (list.isEmpty() && problem == null) {
                item { Text("Nothing downloading. Tap a release in Explore to send it here.", color = Palette.TextDim, modifier = Modifier.padding(20.dp)) }
            }
            items(list, key = { it.id }) { t ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val pct = (t.percent * 100).toInt()
                    val state = when {
                        t.error.isNotBlank() -> "Error: ${t.error}"
                        t.done -> "Done · in the library after the next scan"
                        t.paused -> "Paused"
                        else -> "%.1f MB/s".format(t.rateDown / 1e6) + if (t.eta > 0) " · ${t.eta / 60} min left" else ""
                    }
                    Text("$pct% of ${com.jainz.memc.ui.Format.size(t.size)} · $state", style = MaterialTheme.typography.bodySmall, color = if (t.error.isNotBlank()) Palette.Danger else Palette.TextDim)
                    LinearProgressIndicator(progress = { t.percent.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = Palette.Accent)
                    Row {
                        TextButton(onClick = { scope.launch { runCatching { MediaServer.torrentAction(g, t.id, if (t.paused) "start" else "stop") }; tick++ } }) {
                            Text(if (t.paused) "Resume" else "Pause")
                        }
                        TextButton(onClick = { scope.launch { runCatching { MediaServer.torrentAction(g, t.id, "remove") }; tick++ } }) {
                            Text("Remove from list")
                        }
                    }
                }
            }
        }
    }
}
