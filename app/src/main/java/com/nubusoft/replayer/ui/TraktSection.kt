// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.momentText
import com.nubusoft.replayer.remote.qrBitmap
import com.nubusoft.replayer.trakt.Trakt
import com.nubusoft.replayer.trakt.TraktProblem
import com.nubusoft.replayer.trakt.TraktSetup
import com.nubusoft.replayer.trakt.TraktState

/** Settings → Trakt (standard B993 to B997): one switch. Link with a code, say what to do with this device's history, unlink. */
@Composable
internal fun TraktSection(trakt: Trakt) = TraktBlock(trakt.state.value, trakt::link, trakt::cancelLink, trakt::choose, trakt::syncNow, trakt::unlink)

private enum class TraktControl { LINK, CANCEL, MERGE, UNLINK }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TraktBlock(state: TraktState, onLink: () -> Unit, onCancel: () -> Unit, onChoose: (TraktSetup) -> Unit, onSync: () -> Unit, onUnlink: () -> Unit) {
    var discarding by remember { mutableStateOf(false) }
    val focus = remember { FocusTo() }
    // Whatever had the focus goes with its state: what comes in its place takes it, if it was here (standard B407).
    val inside = remember { booleanArrayOf(false) }
    val shown = remember { arrayOf(state::class) }
    if (shown[0] != state::class) {
        shown[0] = state::class
        if (inside[0]) focus.next = when (state) {
            is TraktState.Unlinked -> TraktControl.LINK
            TraktState.Starting, is TraktState.Code -> TraktControl.CANCEL
            TraktState.Choose -> TraktControl.MERGE
            is TraktState.Linked -> TraktControl.UNLINK // the other is disabled while it syncs
        }
    }
    Column(Modifier.onFocusChanged { inside[0] = it.hasFocus }) {
        SettingsSection(stringResource(R.string.trakt), stringResource(R.string.trakt_help)) {
            Small(R.string.trakt_privacy)
            when (state) {
                is TraktState.Unlinked -> {
                    Problem(state.problem)
                    TvButton(onLink, focus.on(TraktControl.LINK)) { Text(stringResource(R.string.trakt_link)) }
                }
                TraktState.Starting -> {
                    Text(stringResource(R.string.trakt_starting), color = Tokens.textSecondary)
                    TvOutlinedButton(onCancel, focus.on(TraktControl.CANCEL)) { Text(stringResource(R.string.cancel)) }
                }
                is TraktState.Code -> Code(state, onCancel, focus)
                TraktState.Choose -> {
                    Text(stringResource(R.string.trakt_choose))
                    Choice(R.string.trakt_merge_help) { TvButton({ onChoose(TraktSetup.MERGE) }, focus.on(TraktControl.MERGE)) { Text(stringResource(R.string.trakt_merge)) } }
                    Choice(R.string.trakt_discard_help) { TvOutlinedButton({ discarding = true }) { Text(stringResource(R.string.trakt_discard)) } }
                    Choice(R.string.trakt_unlink_help) { TvOutlinedButton(onUnlink) { Text(stringResource(R.string.trakt_unlink)) } }
                }
                is TraktState.Linked -> {
                    Text(stringResource(if (state.first) R.string.trakt_first_sync else if (state.busy) R.string.trakt_syncing else R.string.trakt_linked))
                    val context = LocalContext.current
                    Small(state.synced?.let { stringResource(R.string.trakt_last_sync, momentText(context, it)) } ?: stringResource(R.string.trakt_never_synced))
                    Problem(state.problem)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                        TvButton(onSync, enabled = !state.busy) { Text(stringResource(R.string.trakt_sync_now)) }
                        TvOutlinedButton(onUnlink, focus.on(TraktControl.UNLINK)) { Text(stringResource(R.string.trakt_unlink)) }
                    }
                    Small(R.string.trakt_unlink_help)
                }
            }
            Small(R.string.trakt_notice)
        }
    }
    focus.Send()
    if (discarding) {
        val no = remember { FocusRequester() }
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { no.requestFocus() } }
        AskDialog(
            { discarding = false }, stringResource(R.string.trakt_discard),
            confirm = { TvButton({ discarding = false; onChoose(TraktSetup.DISCARD) }) { Text(stringResource(R.string.trakt_discard_confirm)) } },
            dismiss = { TvOutlinedButton({ discarding = false }, Modifier.focusRequester(no)) { Text(stringResource(R.string.cancel)) } },
        ) { Text(stringResource(R.string.trakt_discard_warning)) }
    }
}

/** A TV has no browser worth typing in: a phone opens the address from its picture. Elsewhere a button does. */
@Composable
private fun Code(state: TraktState.Code, onCancel: () -> Unit, focus: FocusTo) {
    val tv = isTv()
    val browser = LocalUriHandler.current
    Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s3), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f, fill = false), Arrangement.spacedBy(Tokens.s2)) {
            Text(stringResource(R.string.trakt_code_help, state.url))
            Text(state.code, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Tokens.accentText)
            if (!tv) TvButton({ runCatching { browser.openUri(state.url) } }) { Text(stringResource(R.string.trakt_open)) }
            TvOutlinedButton(onCancel, focus.on(TraktControl.CANCEL)) { Text(stringResource(R.string.cancel)) }
        }
        if (tv) Image(remember(state.url) { qrBitmap(state.url, 320).asImageBitmap() }, null, Modifier.size(Specs.Settings.traktQr))
    }
}

@Composable
private fun Choice(help: Int, button: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { button(); Small(help) }

@Composable
private fun Small(text: Int) = Small(stringResource(text))

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary)

@Composable
private fun Problem(p: TraktProblem?) {
    // That some titles stay here only is nothing broken (standard B1005).
    if (p != null) Text(stringResource(problemText(p)), color = if (p == TraktProblem.FULL) Tokens.textSecondary else Tokens.danger)
}

internal fun problemText(p: TraktProblem): Int = when (p) {
    TraktProblem.NETWORK -> R.string.trakt_problem_network
    TraktProblem.RESPONSE -> R.string.trakt_problem_response
    TraktProblem.RATE -> R.string.trakt_problem_rate
    TraktProblem.FULL -> R.string.trakt_problem_full
    TraktProblem.LOST -> R.string.trakt_problem_lost
    TraktProblem.REFUSED -> R.string.trakt_problem_refused
    TraktProblem.DENIED -> R.string.trakt_problem_denied
    TraktProblem.EXPIRED -> R.string.trakt_problem_expired
    TraktProblem.NOT_REVOKED -> R.string.trakt_problem_not_revoked
}
