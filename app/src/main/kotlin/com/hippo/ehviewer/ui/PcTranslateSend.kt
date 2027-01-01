package com.hippo.ehviewer.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.pctranslate.PcAuthException
import com.hippo.ehviewer.pctranslate.PcClient
import com.hippo.ehviewer.pctranslate.PcFolder
import com.hippo.ehviewer.pctranslate.PcFolders
import com.hippo.ehviewer.pctranslate.PcFound
import com.hippo.ehviewer.pctranslate.PcHttpException
import com.hippo.ehviewer.pctranslate.PcLocateMatch
import com.hippo.ehviewer.pctranslate.PcLocateQuery
import com.hippo.ehviewer.pctranslate.PcServer
import com.hippo.ehviewer.pctranslate.PcState
import com.hippo.ehviewer.pctranslate.PcTranslate
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.EhAlertDialog
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.ui.tools.awaitSelectItem
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.FileUtils
import java.io.IOException
import java.time.LocalDate
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.tarsin.snackbar
import moe.tarsin.string

/**
 * Fork: 「发到电脑翻译」 from the download list: finds and pairs the PC the first time, asks which batch folder on the
 * PC to put them in, then queues them for [com.hippo.ehviewer.pctranslate.PcTranslateWork].
 */
context(_: Context, _: DialogState, _: SnackbarHostState, _: CoroutineScope)
suspend fun sendToPc(infos: Collection<DownloadInfo>) {
    val sendable = infos.filter(PcTranslate::sendable)
    if (sendable.isEmpty()) {
        snackbar(string(R.string.pc_translate_none_sendable))
        return
    }
    var server = connectPc() ?: return
    val folders = try {
        PcClient.folders(server)
    } catch (e: PcAuthException) {
        PcTranslate.setServer(null)
        server = connectPc() ?: return
        runCatching { PcClient.folders(server) }.getOrElse {
            snackbar(string(R.string.pc_translate_unreachable, it.message))
            return
        }
    } catch (e: IOException) {
        snackbar(string(R.string.pc_translate_unreachable, e.message))
        return
    }
    val size = PcTranslate.sizeOf(sendable)
    val today = folders.suggest.ifEmpty { LocalDate.now().toString() }
    val locateQueries = sendable.map {
        PcLocateQuery(gid = it.gid, title = EhUtils.getSuitableTitle(it), dir = it.dirname ?: "${it.gid}")
    }
    val located = runCatching { PcClient.locate(server, locateQueries) }
        .getOrDefault(emptyList())
        .associateBy { it.gid }
    val preferredFolder = resolvePreferredLocateFolder(sendable.map { it.gid }, located)
    val folder = awaitPickFolder(server, folders, today, sendable.size, size, preferredFolder, located)
    val folderOverrides = located.mapValues { it.value.folder }
    PcTranslate.send(sendable, folder, today, folderOverrides)
    val skipped = infos.size - sendable.size
    val distinctTargets = sendable.map { folderOverrides[it.gid] ?: folder }.distinct()
    val queuedMsg = if (distinctTargets.size == 1) {
        string(R.string.pc_translate_queued, sendable.size, distinctTargets.single())
    } else {
        string(R.string.pc_translate_queued_multi, sendable.size, located.size, folder)
    }
    snackbar(
        queuedMsg +
            if (skipped > 0) string(R.string.pc_translate_skipped, skipped) else "",
    )
}

/**
 * The PC paired before, or one found on the network and paired now with the code it shows ([force]: look again even
 * when paired). Null when none was found or picked.
 */
context(_: Context, _: DialogState, _: SnackbarHostState, scope: CoroutineScope)
suspend fun connectPc(force: Boolean = false): PcServer? {
    if (!force) PcTranslate.server?.let { return it }
    // Not waited for: a snackbar is up for seconds
    val searching = scope.launch { snackbar(string(R.string.pc_translate_searching)) }
    val found = runCatching { PcClient.discover() }.getOrDefault(emptyList())
    searching.cancel()
    val pc = when (found.size) {
        0 -> {
            val address = awaitInputText(
                initial = PcTranslate.server?.let { "${it.host}:${it.port}" }.orEmpty(),
                title = string(R.string.pc_translate_not_found),
                hint = string(R.string.pc_translate_address),
            ).trim()
            if (address.isEmpty()) return null
            val colon = address.lastIndexOf(':')
            val port = address.substring(colon + 1).toIntOrNull()?.takeIf { colon > 0 && address.count { it == ':' } == 1 }
            val host = if (port != null) address.substring(0, colon) else address
            PcFound(name = host, host = host, port = port ?: PcClient.DEFAULT_PORT, id = "")
        }
        1 -> found.single()
        else -> found[awaitSelectItem(found.map { "${it.name}（${it.host}）" }, R.string.pc_translate_pick_pc)]
    }
    val known = PcTranslate.server
    if (known != null && known.id.isNotEmpty() && known.id == pc.id) {
        // The same PC at a new address: no need to pair again
        return known.copy(host = pc.host, port = pc.port).also { PcTranslate.setServer(it) }
    }
    var error: String? = null
    while (true) {
        val code = awaitInputText(
            title = string(R.string.pc_translate_pair_title, pc.name),
            hint = error ?: string(R.string.pc_translate_pair_hint),
            isNumber = true,
        )
        try {
            val server = PcClient.pair(pc.host, pc.port, code, PcTranslate.deviceName())
            PcTranslate.setServer(server)
            scope.launch { snackbar(string(R.string.pc_translate_paired_with, server.name)) }
            return server
        } catch (e: PcHttpException) {
            error = string(R.string.pc_translate_pair_failed, e.message)
        } catch (e: IOException) {
            snackbar(string(R.string.pc_translate_unreachable, e.message))
            return null
        }
    }
}

// Matches date batch folders such as "2026-12-31", "2026-12-31-2", "2026.12.31", "2026_12_31", or "20261231"
private val DATE_SEP_REGEX = Regex("""^\s*((?:19|20)\d{2})[-._](\d{1,2})[-._](\d{1,2})(?:$|[^\d])""")
private val DATE_COMPACT_REGEX = Regex("""^\s*((?:19|20)\d{2})(\d{2})(\d{2})(?:$|[^\d])""")

/** Parses a date-prefixed folder name into a sortable YYYYMMDD key, or null for non-date folders. */
internal fun parseDateFolderKey(name: String): Int? {
    val match = DATE_SEP_REGEX.find(name) ?: DATE_COMPACT_REGEX.find(name) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31) return null
    return year * 10_000 + month * 100 + day
}

/**
 * Fork: orders PC batch folders with date folders (e.g. `20xx-xx-xx`) first (today first, then newest date first),
 * followed by all other folders in their original order.
 */
internal fun sortPcFolders(folders: List<PcFolder>, today: String): List<PcFolder> {
    val dated = mutableListOf<Pair<PcFolder, Int>>()
    val others = mutableListOf<PcFolder>()
    for (folder in folders) {
        val key = parseDateFolderKey(folder.name)
        if (key != null) {
            dated += folder to key
        } else {
            others += folder
        }
    }
    val sortedDated = dated.sortedWith(
        compareByDescending<Pair<PcFolder, Int>> { it.first.name == today }
            .thenByDescending { it.second }
            .thenByDescending { it.first.name },
    ).map { it.first }
    return sortedDated + others
}

/** Picks the folder to pre-select when sending [gids]: if all located matches share one folder, prefer it. */
internal fun resolvePreferredLocateFolder(
    gids: Collection<Long>,
    located: Map<Long, PcLocateMatch>,
): String? {
    val folders = gids.mapNotNull { located[it]?.folder?.takeIf(String::isNotEmpty) }.distinct()
    return folders.singleOrNull()
}

/** The batch folder on the PC to put them in: a new one of [today] first (or today's, when there), then date folders, then the others. */
context(_: Context, _: DialogState)
private suspend fun awaitPickFolder(
    server: PcServer,
    folders: PcFolders,
    today: String,
    count: Int,
    size: Long,
    preferredFolder: String? = null,
    located: Map<Long, PcLocateMatch> = emptyMap(),
): String {
    val ordered = sortPcFolders(folders.folders, today)
    val names = ordered.map { it.name }
    val other = string(R.string.pc_translate_other_folder)
    val rows = buildList {
        if (preferredFolder != null && preferredFolder !in names && preferredFolder != today) {
            add(preferredFolder to preferredFolder to string(R.string.pc_translate_located_folder_tag))
        }
        if (today !in names) add(today to string(R.string.pc_translate_new_folder, today) to string(R.string.pc_translate_new_folder_default))
        ordered.forEach { f ->
            val sub = if (f.untranslated > 0) {
                string(R.string.pc_translate_folder_untranslated, f.count, f.untranslated)
            } else {
                string(R.string.pc_translate_folder_count, f.count)
            }
            add(f.name to f.name to sub)
        }
        add("" to other to "")
    }
    val last = PcTranslate.lastFolder(today)
    val initial = preferredFolder?.let { p -> rows.indexOfFirst { it.first.first == p }.takeIf { it >= 0 } }
        ?: rows.indexOfFirst { it.first.first == last }.takeIf { it >= 0 }
        ?: 0
    val summary = string(R.string.pc_translate_send_summary, server.name, count, FileUtils.humanReadableByteCount(size))
    val locateHint = buildLocateHint(count, located)
    val picked = dialog<Int> { cont ->
        var selected by remember { mutableIntStateOf(initial) }
        EhAlertDialog(
            onDismissRequest = { cont.cancel() },
            confirmButton = {
                TextButton(onClick = { cont.resume(selected) }, shapes = ButtonDefaults.shapes()) {
                    Text(text = stringResource(id = R.string.pc_translate_send_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { cont.cancel() }, shapes = ButtonDefaults.shapes()) {
                    Text(text = stringResource(id = android.R.string.cancel))
                }
            },
            title = { Text(text = stringResource(id = R.string.pc_translate_send_title)) },
            text = {
                Column {
                    Text(text = summary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
                    if (locateHint != null) {
                        Text(
                            text = locateHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        rows.forEachIndexed { index, (title, sub) ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(ShapeDefaults.Small).clickable { selected = index }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = index == selected, onClick = { selected = index })
                                Column {
                                    Text(text = title.second, style = MaterialTheme.typography.bodyLarge)
                                    if (sub.isNotEmpty()) Text(text = sub, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
        )
    }
    val name = rows[picked].first.first
    if (name.isNotEmpty()) return name
    return awaitInputText(initial = today, title = other, hint = string(R.string.pc_translate_folder_name)).trim().ifEmpty { today }
}

context(_: Context)
private fun buildLocateHint(totalCount: Int, located: Map<Long, PcLocateMatch>): String? {
    if (located.isEmpty()) return null
    val matches = located.values.toList()
    val folders = matches.map { it.folder }.distinct()
    return if (totalCount == 1) {
        val m = matches.single()
        if (m.match == "same_work") {
            string(R.string.pc_translate_locate_hint_single_same_work, m.folder)
        } else {
            string(R.string.pc_translate_locate_hint_single_gid, m.folder)
        }
    } else if (folders.size == 1 && matches.size == totalCount) {
        string(R.string.pc_translate_locate_hint_all_same, matches.size, folders.single())
    } else {
        string(R.string.pc_translate_locate_hint_mixed, matches.size, folders.joinToString("、"))
    }
}

/** On a download card: where it is with the PC translation, with the percent while it moves; nothing when never sent. */
@Composable
fun PcTranslateBadge(gid: Long, modifier: Modifier = Modifier) {
    val items by PcTranslate.items.collectAsState()
    val transfer by PcTranslate.transfer.collectAsState()
    val item = items[gid] ?: return
    val moving = transfer?.takeIf { it.gid == gid }
    val colors = MaterialTheme.colorScheme
    val (text, container, content) = when {
        moving != null -> Triple(
            stringResource(id = if (moving.sending) R.string.pc_translate_badge_sending else R.string.pc_translate_badge_taking, moving.percent.coerceAtLeast(0)),
            colors.primaryContainer,
            colors.onPrimaryContainer,
        )
        item.state == PcState.QUEUED && item.message != null ->
            Triple(stringResource(id = R.string.pc_translate_badge_retrying), colors.errorContainer, colors.onErrorContainer)
        item.state == PcState.QUEUED -> Triple(stringResource(id = R.string.pc_translate_badge_queued), colors.secondaryContainer, colors.onSecondaryContainer)
        item.state == PcState.ON_PC -> Triple(stringResource(id = R.string.pc_translate_badge_on_pc), colors.primaryContainer, colors.onPrimaryContainer)
        item.state == PcState.DONE -> Triple(
            // A revised translation taken back again shows which version is on the card now
            if (item.version >= 2) {
                stringResource(id = R.string.pc_translate_badge_done_version, item.version)
            } else {
                stringResource(id = R.string.pc_translate_badge_done)
            },
            colors.tertiaryContainer,
            colors.onTertiaryContainer,
        )
        item.state == PcState.FAILED -> Triple(stringResource(id = R.string.pc_translate_badge_failed), colors.errorContainer, colors.onErrorContainer)
        else -> return
    }
    Text(
        text = text,
        modifier = modifier.clip(ShapeDefaults.Small).background(container).padding(vertical = 1.dp, horizontal = 6.dp),
        color = content,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
    )
}
