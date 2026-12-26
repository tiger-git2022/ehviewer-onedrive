package com.hippo.ehviewer.ui.main

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Date
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.FloatingGlass
import com.ehviewer.core.ui.component.floatingGlass
import com.ehviewer.core.util.launch
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.sync.AutoDownload
import com.hippo.ehviewer.sync.AutoDownloadIssue
import com.hippo.ehviewer.sync.FavoritesIndexSync
import com.hippo.ehviewer.sync.OneDriveClient
import com.hippo.ehviewer.sync.OneDriveSync
import com.hippo.ehviewer.sync.OneDriveSyncState
import com.hippo.ehviewer.sync.SyncCategory
import com.hippo.ehviewer.sync.cloudFavoritesWorkInfo
import com.hippo.ehviewer.sync.lastCloudFavoritesWorkInfo
import com.hippo.ehviewer.sync.resumeCloudFavoritesWork
import com.hippo.ehviewer.ui.screen.GLASS_BAR_TINT
import com.hippo.ehviewer.ui.settings.SyncLinearProgress
import com.hippo.ehviewer.ui.settings.SyncProgressLine
import com.hippo.ehviewer.ui.settings.SyncProgressLineText
import com.hippo.ehviewer.ui.settings.SyncRingProgress
import com.hippo.ehviewer.ui.settings.stepProgressLine
import com.hippo.ehviewer.ui.settings.stepProgressText
import com.hippo.ehviewer.ui.settings.syncProgressLine
import com.hippo.ehviewer.ui.settings.syncProgressText
import com.hippo.ehviewer.util.addTextToClipboard
import kotlinx.coroutines.CoroutineScope
import moe.tarsin.snackbar
import splitties.init.appCtx

/** The shared favorites changed, the next sync uploads (or deletes) them. */
@Composable
private fun favoritesIndexChanged(): Boolean {
    val indexDirty by OneDriveSyncState.favoritesIndexDirty.collectAsState()
    val export by OneDriveSyncState.exportFavoritesIndex.collectAsState()
    // Sharing turned on after the index was deleted, or off while it is still on OneDrive
    val indexRemoved by OneDriveSyncState.favoritesIndexRemoved.collectAsState()
    return indexDirty && export || export == indexRemoved
}

/** What [OneDriveSyncIcon] shows, the first that applies. */
internal enum class SyncIconState { RUNNING, WAITING, PENDING, FAILED, SUCCEEDED, NOT_SYNCED }

/**
 * Fork: prioritizes normal OneDrive sync (active, pending/dirty, failed, or never synced) above background
 * [CloudFavoritesWork]. Only once normal sync is clean and up-to-date does the toolbar surface the cloud-favorites
 * task (active ring or static waiting icon); any new normal change switches the toolbar back immediately.
 */
internal fun resolveSyncIconState(
    syncing: Boolean,
    manualQueued: Boolean,
    working: Boolean,
    workRunning: Boolean,
    workWaiting: Boolean,
    changesPending: Boolean,
    normalDirty: Boolean,
    indexDirty: Boolean,
    lastSyncFailed: Boolean,
    lastSyncTime: Long,
): SyncIconState = when {
    syncing || manualQueued -> SyncIconState.RUNNING
    changesPending -> SyncIconState.PENDING
    normalDirty && lastSyncTime > 0 -> SyncIconState.PENDING
    lastSyncFailed && lastSyncTime > 0 -> SyncIconState.FAILED
    // Before the first sync everything is to upload: "not synced" says it better
    lastSyncTime <= 0 -> SyncIconState.NOT_SYNCED
    working || workRunning -> SyncIconState.RUNNING
    workWaiting -> SyncIconState.WAITING
    indexDirty -> SyncIconState.PENDING
    else -> SyncIconState.SUCCEEDED
}

/**
 * State of the OneDrive sync in a toolbar (fork-only feature): not synced yet, changes waiting for a sync, syncing
 * (a ring filling up with the progress, also while the cloud favorites are read in the background), synced, or
 * failed. A tap syncs now, or shows the step while syncing. Changes only a manual sync takes (settings, quick
 * searches, download lists) do not count as waiting. Nothing is shown without a OneDrive account.
 */
@Composable
context(_: CoroutineScope, _: SnackbarHostState)
fun OneDriveSyncIcon(onSynced: () -> Unit = {}) {
    if (!OneDriveClient.isSupported) return
    val account by OneDriveSyncState.accountId.collectAsState()
    if (account == null) return
    val syncing by OneDriveSync.running.collectAsState()
    // Queued as work, not started yet
    val manualQueued by OneDriveSync.manualSyncQueued.collectAsState()
    val syncProgress by OneDriveSync.progress.collectAsState()
    val working by FavoritesIndexSync.working.collectAsState()
    val workProgress by FavoritesIndexSync.workProgress.collectAsState()
    // Queued to go on later: the shared favorites it changed are not "waiting" for the user, it uploads them itself
    val workInfo by remember { cloudFavoritesWorkInfo(appCtx) }.collectAsState(initial = lastCloudFavoritesWorkInfo)
    val export by OneDriveSyncState.exportFavoritesIndex.collectAsState()
    val workRunning = export && workInfo.running
    val workWaiting = export && workInfo.waiting
    val changesPending by OneDriveSync.changesPending.collectAsState()
    val countdown by OneDriveSync.changeSyncCountdown.collectAsState()
    val lastSyncTime by OneDriveSyncState.lastSyncTime.collectAsState()
    val lastSyncFailed by OneDriveSyncState.lastSyncFailed.collectAsState()
    // Local changes not synced yet, also when no sync is scheduled for them (sync on change turned off)
    val normalDirty = SyncCategory.entries.filter { it.automatic }.map { category ->
        val changed by OneDriveSyncState.dirty(category).collectAsState()
        changed && OneDriveSyncState.isEnabled(category)
    }.any { it }
    val indexDirty = favoritesIndexChanged()
    val state = resolveSyncIconState(
        syncing = syncing,
        manualQueued = manualQueued,
        working = working,
        workRunning = workRunning,
        workWaiting = workWaiting,
        changesPending = changesPending,
        normalDirty = normalDirty,
        indexDirty = indexDirty,
        lastSyncFailed = lastSyncFailed,
        lastSyncTime = lastSyncTime,
    )
    val ipBanUntil by OneDriveSyncState.cloudFavoritesIpBanUntil.collectAsState()
    val nextRunAt = workInfo.nextRunAt
    val context = LocalContext.current
    val runningText = when {
        syncing -> syncProgress?.let { syncProgressText(it) }
        working -> workProgress?.let { stepProgressText(it) }
        manualQueued -> stringResource(id = R.string.onedrive_sync_running)
        ipBanUntil > System.currentTimeMillis() -> stringResource(
            id = R.string.onedrive_sync_cloud_favorites_work_ip_banned,
            DateFormat.getTimeFormat(context).format(Date(ipBanUntil)),
        )
        nextRunAt != null && nextRunAt > System.currentTimeMillis() -> stringResource(
            id = R.string.onedrive_sync_cloud_favorites_status_waiting_at,
            DateFormat.getTimeFormat(context).format(Date(nextRunAt)),
        )
        else -> stringResource(id = R.string.onedrive_sync_cloud_favorites_work_queued)
    }
    val runningFraction = when {
        syncing -> syncProgress?.fraction
        working -> workProgress?.fraction
        else -> null
    }
    val description = when (state) {
        SyncIconState.RUNNING, SyncIconState.WAITING -> runningText ?: stringResource(id = R.string.onedrive_sync_running)
        SyncIconState.PENDING -> stringResource(id = R.string.onedrive_sync_status_pending)
        SyncIconState.FAILED -> stringResource(id = R.string.onedrive_sync_status_failed)
        SyncIconState.SUCCEEDED -> stringResource(id = R.string.onedrive_sync_status_succeeded)
        SyncIconState.NOT_SYNCED -> stringResource(id = R.string.onedrive_sync_never)
    }
    IconButton(
        onClick = {
            launch {
                when (state) {
                    SyncIconState.RUNNING -> snackbar(description)
                    // Normal sync is already clean: waiting cloud-favorites task resumes in the foreground
                    SyncIconState.WAITING -> {
                        resumeCloudFavoritesWork(appCtx)
                        snackbar(appCtx.getString(R.string.onedrive_sync_cloud_favorites_resumed))
                    }
                    // Pending, failed, not synced, or succeeded: always trigger normal OneDrive sync
                    else -> {
                        val result = OneDriveSync.syncManually()
                        onSynced()
                        snackbar(OneDriveSync.summaryOf(result))
                    }
                }
            }
        },
        modifier = Modifier.semantics { contentDescription = description },
        shapes = IconButtonDefaults.shapes(),
    ) {
        when (state) {
            SyncIconState.RUNNING -> SyncRingProgress(
                fraction = runningFraction,
                color = LocalContentColor.current,
                modifier = Modifier.size(22.dp).graphicsLayer {},
            )
            // Fork: waiting/paused work (IP-ban cooldown, Wi-Fi wait, retry backoff) renders a static icon with 0 redraws
            SyncIconState.WAITING -> Icon(imageVector = Icons.Default.PauseCircleOutline, contentDescription = null)
            // Fork: with a countdown, how long the changes still wait
            SyncIconState.PENDING -> countdown?.let { SyncCountdownIcon(it) } ?: Icon(imageVector = Icons.Default.Schedule, contentDescription = null)
            SyncIconState.FAILED -> Icon(imageVector = Icons.Default.SyncProblem, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            SyncIconState.SUCCEEDED -> Icon(imageVector = Icons.Default.DoneAll, contentDescription = null)
            SyncIconState.NOT_SYNCED -> Icon(imageVector = Icons.Default.Sync, contentDescription = null)
        }
    }
}

/**
 * The progress of a running sync or cloud favorites work below the search bar, so it is seen without tapping the sync
 * icon; nothing while neither runs, or with the option turned off. [onHeightChanged]: its height in pixels, 0 hidden.
 */
@Composable
fun OneDriveSyncProgressBanner(onHeightChanged: (Int) -> Unit, modifier: Modifier = Modifier, glass: FloatingGlass? = null) {
    val account by OneDriveSyncState.accountId.collectAsState()
    val enabled by OneDriveSyncState.showProgressBar.collectAsState()
    val syncing by OneDriveSync.running.collectAsState()
    val syncProgress by OneDriveSync.progress.collectAsState()
    val working by FavoritesIndexSync.working.collectAsState()
    val workProgress by FavoritesIndexSync.workProgress.collectAsState()
    val workInfo by remember { cloudFavoritesWorkInfo(appCtx) }.collectAsState(initial = lastCloudFavoritesWorkInfo)
    val export by OneDriveSyncState.exportFavoritesIndex.collectAsState()
    val ipBanUntil by OneDriveSyncState.cloudFavoritesIpBanUntil.collectAsState()
    val nextRunAt = workInfo.nextRunAt
    val context = LocalContext.current
    val queued = export && workInfo.active
    val shown = OneDriveClient.isSupported && account != null && enabled && (syncing || working || queued)
    val autoDownloadIssue by AutoDownload.issue.collectAsState()
    // A sync and the work at once: the sync is short, it shows first
    // Fork: the numbers on the right stay whole on a narrow screen, see SyncProgressLineText
    val text = when {
        syncing -> syncProgress?.let { syncProgressLine(it) } ?: SyncProgressLine(stringResource(id = R.string.onedrive_sync_running))
        working -> workProgress?.let { stepProgressLine(it) } ?: SyncProgressLine(stringResource(id = R.string.onedrive_sync_favorites_index_refreshing))
        ipBanUntil > System.currentTimeMillis() -> SyncProgressLine(
            stringResource(
                id = R.string.onedrive_sync_cloud_favorites_work_ip_banned,
                DateFormat.getTimeFormat(context).format(Date(ipBanUntil)),
            ),
        )
        nextRunAt != null && nextRunAt > System.currentTimeMillis() -> SyncProgressLine(
            stringResource(
                id = R.string.onedrive_sync_cloud_favorites_status_waiting_at,
                DateFormat.getTimeFormat(context).format(Date(nextRunAt)),
            ),
        )
        else -> SyncProgressLine(stringResource(id = R.string.onedrive_sync_cloud_favorites_work_queued))
    }
    val fraction = when {
        syncing -> syncProgress?.fraction
        working -> workProgress?.fraction
        else -> null
    }
    // Keeps the last text while it hides
    val last = remember { arrayOfNulls<Pair<SyncProgressLine, Float?>>(1) }
    if (shown) last[0] = text to fraction
    val lastIssue = remember { arrayOfNulls<AutoDownloadIssue>(1) }
    if (autoDownloadIssue != null) lastIssue[0] = autoDownloadIssue
    var showIssueDialog by remember { mutableStateOf(false) }
    val activeIssue = autoDownloadIssue
    if (showIssueDialog && activeIssue != null) {
        AlertDialog(
            onDismissRequest = { showIssueDialog = false },
            title = {
                Text(
                    text = stringResource(
                        id = R.string.onedrive_sync_auto_download_failed_title,
                        stringResource(id = activeIssue.stage.labelRes),
                    ),
                )
            },
            text = {
                SelectionContainer(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = activeIssue.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            with(context) { addTextToClipboard(activeIssue.message, useToast = true) }
                        },
                    ) {
                        Text(text = stringResource(id = R.string.action_copy))
                    }
                    TextButton(
                        onClick = {
                            showIssueDialog = false
                            AutoDownload.retryNow()
                        },
                    ) {
                        Text(text = stringResource(id = R.string.onedrive_sync_auto_download_retry))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showIssueDialog = false }) {
                    Text(text = stringResource(id = R.string.select_text_close))
                }
            },
        )
    }
    // Fork: the height is measured around the animation, not on it: hidden, AnimatedVisibility lays out nothing at all,
    // so its own size was never reported as 0 and the list kept the room of the last bar, an empty gap below the search
    // bar. Not set to 0 when leaving the screen: the page saves the height to restore the same top padding on coming
    // back from a gallery, and a 0 saved there moved the list up by the height of the bar on each return
    Box(modifier = modifier.onSizeChanged { onHeightChanged(it.height) }) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AnimatedVisibility(
                visible = shown,
                modifier = Modifier.fillMaxWidth(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val (shownText, shownFraction) = last[0] ?: return@AnimatedVisibility
                val shape = MaterialTheme.shapes.large
                val color = MaterialTheme.colorScheme.surfaceContainerHigh
                // Fork: liquid glass when the search bar is, see LiquidGlass.kt
                Surface(
                    shape = shape,
                    color = if (glass != null) Color.Transparent else color,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp).floatingGlass(glass, shape, color.copy(alpha = GLASS_BAR_TINT)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SyncProgressLineText(
                            line = shownText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        // Waiting to go on: no bar, nothing moves
                        if (syncing || working) {
                            SyncLinearProgress(
                                fraction = shownFraction,
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).graphicsLayer {},
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = autoDownloadIssue != null,
                modifier = Modifier.fillMaxWidth(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val shownIssue = lastIssue[0] ?: return@AnimatedVisibility
                val shape = MaterialTheme.shapes.large
                val color = MaterialTheme.colorScheme.errorContainer
                val contentColor = MaterialTheme.colorScheme.onErrorContainer
                Surface(
                    shape = shape,
                    color = if (glass != null) Color.Transparent else color,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp).floatingGlass(glass, shape, color.copy(alpha = 0.82f)),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.padding(top = 2.dp).size(18.dp),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showIssueDialog = true }
                                .padding(start = 10.dp, end = 4.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    id = R.string.onedrive_sync_auto_download_failed_title,
                                    stringResource(id = shownIssue.stage.labelRes),
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = shownIssue.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = contentColor,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                        TextButton(
                            onClick = { AutoDownload.retryNow() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(id = R.string.onedrive_sync_auto_download_retry),
                                style = MaterialTheme.typography.labelMedium,
                                color = contentColor,
                            )
                        }
                        IconButton(
                            onClick = { AutoDownload.dismissIssue() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(id = android.R.string.cancel),
                                tint = contentColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
