/*
 * Copyright 2019 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisallowComposableCalls
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.paging.compose.LazyPagingItems
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.ui.util.launchInVM
import com.ehviewer.core.ui.util.rememberUpdatedStateInVM
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.sync.FavoritesIndexSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** Fork: live favorite slot and folder name of a gallery item. */
data class FavoriteStatus(val slot: Int, val name: String?)

object FavouriteStatusRouter {
    fun notify(galleryInfo: GalleryInfo) {
        globalFlow.tryEmit(galleryInfo)
    }

    private val listenerScope = CoroutineScope(Dispatchers.IO)

    // Fork: larger buffer so batch favorite updates never drop notifications
    val globalFlow = MutableSharedFlow<GalleryInfo>(extraBufferCapacity = 64).apply {
        listenerScope.launch {
            collect { info ->
                EhDB.updateFavoriteSlot(info.gid, info.favoriteSlot)
                FavoritesIndexSync.onFavoriteChanged(info)
            }
        }
    }

    suspend fun collect(collector: FlowCollector<GalleryInfo>): Nothing = globalFlow.collect(collector)

    @Stable
    @Composable
    inline fun <R> collectAsState(initial: GalleryInfo, crossinline transform: @DisallowComposableCalls (Int) -> R): State<R> {
        val state = remember(initial.gid, initial.favoriteSlot) {
            mutableStateOf(transform(initial.favoriteSlot))
        }
        LaunchedEffect(initial.gid, state) {
            globalFlow.collect { info ->
                if (info.gid == initial.gid) {
                    state.value = transform(info.favoriteSlot)
                }
            }
        }
        return state
    }

    /** Fork: observes both [GalleryInfo.favoriteSlot] and [GalleryInfo.favoriteName], resetting whenever [initial] updates. */
    @Stable
    @Composable
    fun collectFavoriteStatus(initial: GalleryInfo): State<FavoriteStatus> {
        val state = remember(initial.gid, initial.favoriteSlot, initial.favoriteName) {
            mutableStateOf(FavoriteStatus(initial.favoriteSlot, initial.favoriteName))
        }
        LaunchedEffect(initial.gid, state) {
            globalFlow.collect { info ->
                if (info.gid == initial.gid) {
                    state.value = FavoriteStatus(info.favoriteSlot, info.favoriteName)
                }
            }
        }
        return state
    }

    @Composable
    fun Observe(list: LazyPagingItems<out GalleryInfo>) {
        val realList by rememberUpdatedStateInVM(newValue = list.itemSnapshotList.items)
        launchInVM {
            collect { info ->
                realList.forEach { item ->
                    if (item.gid == info.gid) {
                        item.favoriteSlot = info.favoriteSlot
                        item.favoriteName = info.favoriteName
                    }
                }
            }
        }
    }
}
