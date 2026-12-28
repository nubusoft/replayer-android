// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import com.replayer.app.R
import com.replayer.app.remote.RemoteConfigServer
import com.replayer.app.remote.qrBitmap
import kotlinx.coroutines.delay

private const val EXPIRY_CHECK_MS = 5_000L

/**
 * "Configure from phone": a QR code with the page address and a fresh session key (docs/remote-config.md). The
 * server opens with this dialog and closes with it.
 */
@Composable
fun RemoteConfigDialog(onDismiss: () -> Unit) {
    var server by remember { mutableStateOf<RemoteConfigServer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as com.replayer.app.ReplayerApp
    DisposableEffect(Unit) {
        val s = try {
            RemoteConfigServer.start(app, secure = true)
        } catch (e: Exception) {
            android.util.Log.w("replayer.remote", "not started: ${e.javaClass.simpleName}")
            error = app.getString(R.string.unknown_error)
            null
        }
        server = s
        onDispose { s?.stop() }
    }
    // The server itself refuses after its hour; this closes it and says so.
    var over by remember { mutableStateOf(false) }
    LaunchedEffect(server) {
        val s = server ?: return@LaunchedEffect
        while (!s.expired) delay(EXPIRY_CHECK_MS)
        s.stop()
        over = true
    }
    // Its page goes with it: a touch outside does nothing (standard B500).
    AppDialog(onDismiss, androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false)) {
        Column(
            Modifier.heldKeys().widthIn(max = Specs.Dialog.phonePageWidth).background(MaterialTheme.colorScheme.surface, Tokens.shapeDialog).padding(Tokens.s3),
            verticalArrangement = Arrangement.spacedBy(Tokens.s1),
        ) {
            Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.titleLarge)
            when {
                error != null -> Text(stringResource(R.string.remote_error, error ?: ""), color = MaterialTheme.colorScheme.error)
                over -> Text(stringResource(R.string.remote_over), color = Tokens.textSecondary)
                server == null -> Row(Modifier.padding(Tokens.s3), Arrangement.Center) { CircularProgressIndicator() }
                server!!.url == null -> Text(stringResource(R.string.remote_no_network), color = MaterialTheme.colorScheme.error)
                else -> {
                    val url = server!!.url!!
                    val bitmap = remember(url) { qrBitmap(url, 320) }
                    Image(bitmap.asImageBitmap(), null, Modifier.size(Specs.Dialog.qr))
                    Text(stringResource(R.string.remote_scan), color = Tokens.textSecondary)
                    Text(url.substringBefore('#'), style = MaterialTheme.typography.bodyMedium)
                }
            }
            TvOutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.close)) }
        }
    }
}
