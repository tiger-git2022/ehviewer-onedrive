package com.hippo.ehviewer.ui.screen

import android.content.Context
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.rememberAsyncImagePainter
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.pctranslate.PcItem
import com.hippo.ehviewer.pctranslate.PcState
import com.hippo.ehviewer.pctranslate.PcTransfer
import com.hippo.ehviewer.pctranslate.PcTranslate
import com.hippo.ehviewer.pctranslate.PcTranslateWork
import com.hippo.ehviewer.pctranslate.transferText
import com.hippo.ehviewer.ui.LocalPageBackdrop
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.connectPc
import com.hippo.ehviewer.ui.main.DEFAULT_RATIO
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.main.requestOf
import com.hippo.ehviewer.ui.tools.BarAction
import com.hippo.ehviewer.ui.tools.BarActions
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.shouldCrop
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CoroutineScope
import moe.tarsin.navigate
import moe.tarsin.snackbar
import moe.tarsin.string
import splitties.init.appCtx

/** Fork: 「电脑翻译」, the downloads sent to the PC to translate (see [PcTranslate]), from the menu of the download list. */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.PcTranslateScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val items by PcTranslate.items.collectAsState()
    val transfer by PcTranslate.transfer.collectAsState()
    var server by remember { mutableStateOf(PcTranslate.server) }
    var keepOriginal by remember { mutableStateOf(PcTranslate.keepOriginal) }
    var barBottom by remember { mutableFloatStateOf(0f) }
    // Asks the PC each time the page opens: translations done or repacked meanwhile are taken back now
    LaunchedEffect(Unit) { PcTranslateWork.start(appCtx, force = true) }
    val sections = remember(items) {
        listOf(
            R.string.pc_translate_section_queued to PcState.QUEUED,
            R.string.pc_translate_section_on_pc to PcState.ON_PC,
            R.string.pc_translate_section_failed to PcState.FAILED,
            R.string.pc_translate_section_done to PcState.DONE,
        ).map { (title, state) -> title to items.values.filter { it.state == state }.sortedByDescending { it.time } }
            .filter { it.second.isNotEmpty() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.pc_translate)) },
                navigationIcon = { NavigationIcon() },
                actions = {
                    // Fork: the menu in liquid glass, as the downloads menu that opens this page
                    val checkUpdatesText = stringResource(id = R.string.pc_translate_check_updates)
                    val findAgainText = stringResource(id = R.string.pc_translate_find_again)
                    val deleteAllText = stringResource(id = R.string.pc_translate_delete_all_originals)
                    val unpairText = stringResource(id = R.string.pc_translate_unpair)
                    val menu = buildList {
                        if (server != null) {
                            add(
                                BarAction(checkUpdatesText) {
                                    PcTranslateWork.start(appCtx, force = true)
                                    launch { snackbar(string(R.string.pc_translate_checking)) }
                                },
                            )
                        }
                        add(
                            BarAction(findAgainText) {
                                launch {
                                    connectPc(force = true)?.let { server = it }
                                    PcTranslateWork.start(appCtx, force = true)
                                }
                            },
                        )
                        add(
                            BarAction(deleteAllText) {
                                launch {
                                    val kept = PcTranslate.withBackup()
                                    if (kept.isEmpty()) {
                                        snackbar(string(R.string.pc_translate_no_originals))
                                        return@launch
                                    }
                                    awaitConfirmationOrCancel(confirmText = R.string.pc_translate_delete_original) {
                                        Text(text = stringResource(id = R.string.pc_translate_delete_all_originals_confirm, kept.size))
                                    }
                                    kept.forEach { PcTranslate.deleteBackup(it.gid) }
                                    snackbar(string(R.string.pc_translate_deleted_original))
                                }
                            },
                        )
                        if (server != null) {
                            add(
                                BarAction(unpairText) {
                                    launch {
                                        PcTranslate.setServer(null)
                                        server = null
                                    }
                                },
                            )
                        }
                    }
                    BarActions(
                        actions = menu,
                        maxItemCount = 1,
                        glass = LocalPageBackdrop.current != null,
                        menuBelow = { barBottom },
                    )
                },
                modifier = Modifier.onGloballyPositioned { barBottom = it.boundsInWindow().bottom },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = paddingValues,
        ) {
            item(key = "pc") {
                val pc = server
                ListItem(
                    headlineContent = { Text(text = stringResource(id = R.string.pc_translate_pc)) },
                    supportingContent = {
                        Text(text = pc?.let { "${it.name} · ${it.host}:${it.port}" } ?: stringResource(id = R.string.pc_translate_no_pc))
                    },
                    modifier = Modifier.clickable {
                        launch {
                            connectPc(force = pc == null)?.let { server = it }
                            PcTranslateWork.start(appCtx, force = true)
                            if (pc != null) snackbar(string(R.string.pc_translate_checking))
                        }
                    },
                )
            }
            item(key = "keep") {
                ListItem(
                    headlineContent = { Text(text = stringResource(id = R.string.pc_translate_keep_original)) },
                    supportingContent = { Text(text = stringResource(id = R.string.pc_translate_keep_original_summary)) },
                    trailingContent = {
                        Switch(checked = keepOriginal, onCheckedChange = {
                            keepOriginal = it
                            launch { PcTranslate.setKeepOriginal(it) }
                        })
                    },
                )
            }
            if (sections.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(id = R.string.pc_translate_empty),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            sections.forEach { (title, list) ->
                item(key = "h$title") {
                    Text(
                        text = stringResource(id = title, list.size),
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                items(list, key = { it.gid }) { item ->
                    val moving = transfer?.takeIf { it.gid == item.gid }
                    PcItemRow(item = item, moving = moving)
                }
            }
        }
    }
}

@Composable
context(_: DestinationsNavigator)
private fun PcItemThumb(info: DownloadInfo?) {
    val modifier = Modifier.width(56.dp).aspectRatio(DEFAULT_RATIO)
    if (info == null) {
        // Not in the downloads anymore: an empty card keeps the titles in line
        Card(modifier = modifier) {}
        return
    }
    Card(onClick = { navigate(info.galleryInfo.asDst()) }, modifier = modifier) {
        var contentScale by remember(info.gid) { mutableStateOf(ContentScale.Fit) }
        Image(
            painter = rememberAsyncImagePainter(
                model = requestOf(info),
                onSuccess = { if (it.result.image.shouldCrop) contentScale = ContentScale.Crop },
            ),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
        )
    }
}

@Composable
context(_: Context, _: SnackbarHostState, _: DialogState, _: CoroutineScope, _: DestinationsNavigator)
private fun PcItemRow(item: PcItem, moving: PcTransfer?) {
    val info = remember(item.gid) { DownloadManager.getDownloadInfo(item.gid) }
    Column {
        ListItem(
            // Fork: the cover, as in the download list; a tap opens the gallery
            leadingContent = { PcItemThumb(info) },
            headlineContent = { Text(text = item.title, maxLines = 2) },
            supportingContent = {
                val parts = buildList {
                    add("→ ${item.folder}")
                    if (moving != null) {
                        val bytes = transferText(contextOf<Context>(), moving)
                        add(stringResource(id = if (moving.sending) R.string.pc_translate_sending else R.string.pc_translate_taking, bytes))
                    }
                    if (item.pages > 0 && item.state == PcState.ON_PC) add(stringResource(id = R.string.pc_translate_translated_of, item.translated, item.pages))
                    if (item.state == PcState.DONE) add(stringResource(id = R.string.pc_translate_pages, item.pages))
                    if (item.state == PcState.DONE && item.version >= 2) add(stringResource(id = R.string.pc_translate_version, item.version))
                    item.message?.let { add(it) }
                    if (item.state == PcState.DONE && info != null && PcTranslate.hasBackup(info, item)) add(stringResource(id = R.string.pc_translate_has_backup))
                }
                Text(text = parts.joinToString(" · "))
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (item.state) {
                        PcState.FAILED -> TextButton(onClick = { launch { PcTranslate.retry(item.gid) } }, shapes = ButtonDefaults.shapes()) {
                            Text(text = stringResource(id = R.string.pc_translate_retry))
                        }
                        // Taking back failed: it tries again by itself when the app or this page opens, or now
                        PcState.ON_PC -> if (item.message?.startsWith("取回失败") == true) {
                            TextButton(onClick = { launch { PcTranslate.retry(item.gid) } }, shapes = ButtonDefaults.shapes()) {
                                Text(text = stringResource(id = R.string.pc_translate_retry))
                            }
                        }
                        PcState.DONE -> if (info != null && PcTranslate.hasBackup(info, item)) {
                            TextButton(
                                onClick = {
                                    launch {
                                        awaitConfirmationOrCancel(confirmText = R.string.pc_translate_delete_original) {
                                            Text(text = stringResource(id = R.string.pc_translate_delete_original_confirm))
                                        }
                                        if (PcTranslate.deleteBackup(item.gid)) snackbar(string(R.string.pc_translate_deleted_original))
                                    }
                                },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(text = stringResource(id = R.string.pc_translate_delete_original))
                            }
                            TextButton(
                                onClick = {
                                    launch {
                                        awaitConfirmationOrCancel(confirmText = R.string.pc_translate_restore) {
                                            Text(text = stringResource(id = R.string.pc_translate_restore_confirm))
                                        }
                                        if (PcTranslate.restore(item.gid)) snackbar(string(R.string.pc_translate_restored))
                                    }
                                },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(text = stringResource(id = R.string.pc_translate_restore))
                            }
                        }
                        else -> Unit
                    }
                    TextButton(
                        onClick = {
                            launch {
                                // Taken back with the original kept: taken off the list, the original goes too, not left
                                // behind for 「删除所有原版备份」, which no longer sees it once off the list
                                val withBackup = item.state == PcState.DONE && info != null && PcTranslate.hasBackup(info, item)
                                if (withBackup) {
                                    awaitConfirmationOrCancel(confirmText = R.string.pc_translate_remove_with_original) {
                                        Text(text = stringResource(id = R.string.pc_translate_remove_with_original_confirm))
                                    }
                                }
                                PcTranslate.remove(item.gid, deleteBackup = withBackup)
                                if (withBackup) snackbar(string(R.string.pc_translate_removed_with_original))
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(text = stringResource(id = if (item.state == PcState.QUEUED || item.state == PcState.ON_PC) R.string.pc_translate_cancel else R.string.pc_translate_remove))
                    }
                }
            },
        )
        if (moving != null) {
            if (moving.total > 0) {
                LinearProgressIndicator(
                    progress = { moving.done.toFloat() / moving.total },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
        }
    }
}
