package com.hippo.ehviewer.ui.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.todownload.ToDownload
import com.hippo.ehviewer.util.FavouriteStatusRouter

/**
 * Fork: resolved favorite status for list cards and detail buttons across every gallery source
 * (E-Hentai, 紳士漫畫, PandaChika, split anthology chapters, history, uploads, and downloads).
 */
@Stable
data class FavoriteDisplay(
    val isFavorited: Boolean,
    /** Concise folder label for list cards (e.g. "待下载", "本地收藏", "精选", "待下载 · 精选"). */
    val listLabel: String?,
    /** Full folder label for the detail favorite button (e.g. "本地收藏 · 待下载", "本地收藏", "精选", "精选 · 待下载"). */
    val detailLabel: String?,
)

/**
 * Pure resolver combining cloud favorite slot/name with live local-favorite and 「待下载」 membership.
 * When [inLocal] is null (Room has not emitted its initial snapshot yet), falls back to [favoriteSlot].
 */
fun resolveFavoriteDisplay(
    favoriteSlot: Int,
    favoriteName: String?,
    inLocal: Boolean?,
    inToDownload: Boolean,
    slotNames: List<String>,
    localName: String,
    toDownloadShort: String,
    localToDownloadName: String,
): FavoriteDisplay {
    val hasCloud = favoriteSlot >= 0
    val hasToDownload = inToDownload
    val hasLocal = when (inLocal) {
        true -> true
        false -> hasToDownload
        null -> favoriteSlot == GalleryInfo.LOCAL_FAVORITED || hasToDownload
    }
    if (!hasCloud && !hasLocal) {
        return FavoriteDisplay(isFavorited = false, listLabel = null, detailLabel = null)
    }
    val cloudName = if (hasCloud) {
        favoriteName?.takeIf { it.isNotBlank() }
            ?: slotNames.getOrNull(favoriteSlot)?.takeIf { it.isNotBlank() }
            ?: "Favorites $favoriteSlot"
    } else {
        null
    }
    val listLabel = when {
        cloudName != null && hasToDownload -> "$toDownloadShort · $cloudName"
        cloudName != null -> cloudName
        hasToDownload -> toDownloadShort
        else -> localName
    }
    val detailLabel = when {
        cloudName != null && hasToDownload -> "$cloudName · $toDownloadShort"
        cloudName != null -> cloudName
        hasToDownload -> localToDownloadName
        else -> localName
    }
    return FavoriteDisplay(isFavorited = true, listLabel = listLabel, detailLabel = detailLabel)
}

@Composable
private fun rememberGidInLocal(gid: Long): Boolean? {
    val state = remember(gid) { mutableStateOf(EhDB.localFavGids.value?.let { gid in it }) }
    LaunchedEffect(gid, state) {
        EhDB.localFavGids.collect { set ->
            state.value = set?.let { gid in it }
        }
    }
    return state.value
}

@Composable
private fun rememberGidInToDownload(gid: Long): Boolean {
    val state = remember(gid) { mutableStateOf(gid in ToDownload.gids.value) }
    LaunchedEffect(gid, state) {
        ToDownload.gids.collect { set ->
            state.value = gid in set
        }
    }
    return state.value
}

/** Observes live cloud, local, and 「待下载」 favorite state for [info]. */
@Composable
fun rememberFavoriteDisplay(info: GalleryInfo): FavoriteDisplay {
    val status by FavouriteStatusRouter.collectFavoriteStatus(info)
    val inLocal = rememberGidInLocal(info.gid)
    val inToDownload = rememberGidInToDownload(info.gid)
    val localName = stringResource(R.string.local_favorites)
    val toDownloadShort = stringResource(R.string.to_download)
    val localToDownloadName = stringResource(R.string.local_favorites_to_download)
    return resolveFavoriteDisplay(
        favoriteSlot = status.slot,
        favoriteName = status.name,
        inLocal = inLocal,
        inToDownload = inToDownload,
        slotNames = Settings.favCat.asList(),
        localName = localName,
        toDownloadShort = toDownloadShort,
        localToDownloadName = localToDownloadName,
    )
}
