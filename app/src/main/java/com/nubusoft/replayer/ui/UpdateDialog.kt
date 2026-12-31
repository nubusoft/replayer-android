// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.content.pm.PackageInstaller
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.AppRelease
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.BadAnswer
import com.nubusoft.replayer.data.InstallRefused
import com.nubusoft.replayer.data.UpdateDeclined
import com.nubusoft.replayer.data.appLanguage
import com.nubusoft.replayer.data.mayInstall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Why looking for a new version, or installing it, failed: never the error's own message, which goes nowhere but the log (standard B608). */
internal fun updateErrorText(e: Exception): Int {
    android.util.Log.w("replayer.update", "failed: ${e.javaClass.simpleName}")
    if (e is InstallRefused && e.status == PackageInstaller.STATUS_FAILURE_STORAGE) return R.string.import_why_space
    if (e is UpdateDeclined || e is InstallRefused) return R.string.update_why_declined
    val offline = e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException
    return if (offline) R.string.network_error_unreachable else if (e is BadAnswer) R.string.network_error_other else R.string.unknown_error
}

/** An APK on its way: [progress] of its download, and at 1 Android installs it. */
@Composable
internal fun InstallProgress(progress: Float) {
    Text(stringResource(if (progress < 1f) R.string.update_downloading else R.string.update_installing))
    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = Tokens.accentFill, trackColor = Tokens.surfaceHigh)
}

/** Before an install: what happens where the app may not install yet and Android opens a page of its settings. */
@Composable
internal fun InstallHint() {
    if (!mayInstall(LocalContext.current)) Text(stringResource(R.string.install_permission_hint))
}

/** A new version: what it brings, and Update. It stays open until Android takes over; closing it cancels the download. */
@Composable
fun UpdateDialog(updates: AppUpdates, release: AppRelease) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    val notes = rememberScrollState()
    var error by remember { mutableStateOf<Int?>(null) }
    val close = {
        job?.cancel()
        updates.decline(release)
    }
    fun update() {
        error = null
        progress = 0f
        job = scope.launch {
            try {
                updates.install(release) { progress = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = updateErrorText(e)
            }
            job = null
        }
    }
    WindowDialog(close) {
        // The buttons are one row, so up and down are free to move the text.
        Column(Modifier.keysScroll(notes), verticalArrangement = Arrangement.spacedBy(Tokens.s2)) {
            Text(stringResource(R.string.update_title, release.version), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(if (AppUpdates.reopens) R.string.update_closes else R.string.update_closes_by_hand), style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)
            Text(
                AppRelease.plainNotes(release.notes, appLanguage(LocalContext.current)), Modifier.weight(1f, fill = false).fadeCut(notes).verticalScroll(notes),
                Tokens.textSecondary, style = MaterialTheme.typography.bodySmall,
            )
            error?.let { Text(stringResource(R.string.update_failed, stringResource(it)), color = Tokens.danger) }
            if (job != null) InstallProgress(progress) else InstallHint()
            val first = remember(job != null) { FocusRequester() }
            Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                if (job == null) {
                    TvButton(::update, Modifier.focusRequester(first)) { Text(stringResource(R.string.update_now)) }
                    TvOutlinedButton(close) { Text(stringResource(R.string.update_later)) }
                } else {
                    TvOutlinedButton({ job?.cancel(); job = null }, Modifier.focusRequester(first)) { Text(stringResource(R.string.cancel)) }
                }
            }
            LaunchedEffect(job != null) { runCatching { first.requestFocus() } }
        }
    }
}
