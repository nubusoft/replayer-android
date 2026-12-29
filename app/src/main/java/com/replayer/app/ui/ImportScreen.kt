// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.replayer.app.R
import com.replayer.app.debrid.Debrid
import com.replayer.app.trvl.Holding
import com.replayer.app.trvl.ImportStep
import com.replayer.app.trvl.Part
import com.replayer.app.trvl.Why

/** Moving from trvl (standard F144 to F150): updating trvl, reading it, the question if Replayer has data too, and what came of it. */
@Composable
fun ImportScreen(step: ImportStep, onBring: () -> Unit, onCancel: () -> Unit, onTake: () -> Unit, onRetry: () -> Unit, onKeep: () -> Unit, onUninstall: () -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Tokens.background, contentColor = Tokens.textPrimary) {
        if (step == ImportStep.Working) return@Surface LoadingView(stringResource(R.string.import_title))
        Box(Modifier.fillMaxSize().safeDrawingPadding().tvOverscan().padding(Tokens.s2), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = Specs.Dialog.maxWidth).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Tokens.s2)) {
                Text(stringResource(R.string.import_title), style = MaterialTheme.typography.titleLarge)
                // Another page, another first button.
                // The download's progress is the same page.
                val page: Any = if (step is ImportStep.Updating) ImportStep.Updating::class else step
                val first = remember(page) { FocusRequester() }
                when (step) {
                    ImportStep.Working -> Unit
                    is ImportStep.Offer -> {
                        Text(stringResource(if (step.update) R.string.import_needs_update else R.string.import_offer))
                        if (step.update) InstallHint()
                        Buttons {
                            TvButton(onBring, Modifier.focusRequester(first)) { Text(stringResource(if (step.update) R.string.import_update else R.string.import_title)) }
                            TvOutlinedButton(onClose) { Text(stringResource(R.string.update_later)) }
                        }
                    }
                    is ImportStep.Updating -> {
                        InstallProgress(step.progress)
                        Buttons { TvOutlinedButton(onCancel, Modifier.focusRequester(first)) { Text(stringResource(R.string.cancel)) } }
                    }
                    is ImportStep.Asking -> {
                        Text(stringResource(R.string.import_question))
                        Text(counts("trvl", step.trvl), color = Tokens.textSecondary)
                        Text(counts(APP_NAME, step.own), color = Tokens.textSecondary)
                        // The focus on what loses nothing.
                        Buttons {
                            TvButton(onTake) { Text(stringResource(R.string.import_use_trvl)) }
                            TvOutlinedButton(onKeep, Modifier.focusRequester(first)) { Text(stringResource(R.string.import_keep)) }
                        }
                    }
                    is ImportStep.Failed -> {
                        Text(stringResource(R.string.import_failed, stringResource(step.why.text)))
                        Buttons {
                            TvButton(onRetry, Modifier.focusRequester(first)) { Text(stringResource(R.string.retry)) }
                            TvOutlinedButton(onClose) { Text(stringResource(R.string.close)) }
                        }
                    }
                    // Its data goes with it, and Replayer didn't take it: the focus isn't on that.
                    ImportStep.Kept -> {
                        Text(stringResource(R.string.import_kept))
                        Buttons {
                            TvOutlinedButton(onUninstall) { Text(stringResource(R.string.import_uninstall)) }
                            TvButton(onClose, Modifier.focusRequester(first)) { Text(stringResource(R.string.close)) }
                        }
                    }
                    is ImportStep.Done -> {
                        Text(stringResource(R.string.import_done))
                        if (step.missing.isNotEmpty()) Text(stringResource(R.string.import_missing, step.missing.map { it.label() }.joinToString(", ")), color = Tokens.danger)
                        Buttons {
                            if (step.trvlInstalled) TvButton(onUninstall, Modifier.focusRequester(first)) { Text(stringResource(R.string.import_uninstall)) }
                            TvOutlinedButton(onClose, if (step.trvlInstalled) Modifier else Modifier.focusRequester(first)) { Text(stringResource(R.string.close)) }
                        }
                    }
                }
                key(page) { FocusOnce(first, true) }
            }
        }
    }
}

@Composable
private fun Buttons(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { content() }

@Composable
private fun counts(app: String, of: Holding) = stringResource(R.string.import_counts, app, of.providers, of.list, of.watched, of.resume)

private val Why.text: Int get() = when (this) {
    Why.ABSENT -> R.string.import_why_absent
    Why.NEWER -> R.string.import_why_newer
    Why.UNREADABLE -> R.string.import_why_unreadable
    Why.SPACE -> R.string.import_why_space
    Why.DOWNLOAD -> R.string.import_why_download
    Why.DAMAGED -> R.string.import_why_damaged
    Why.NOT_LAST -> R.string.import_why_not_trvl
    Why.DECLINED -> R.string.import_why_declined
}

@Composable
private fun Part.label(): String = when (this) {
    Part.ALLDEBRID -> Debrid.ALLDEBRID.label
    Part.TORBOX -> Debrid.TORBOX.label
    Part.TMDB -> stringResource(R.string.tmdb)
    Part.NEBULA -> "Nebula"
    Part.REBORN -> "Reborn"
    Part.USENET -> "Usenet"
    Part.NETWORK -> stringResource(R.string.network_servers)
    Part.THEMES -> stringResource(R.string.theme_file)
}
