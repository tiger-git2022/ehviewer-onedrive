package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.hippo.ehviewer.client.parser.GalleryListResult

// Fork: with Settings.hideFavoritedInLists / Settings.onlyFavoritedInLists, gallery lists filter by favorite status

/** A page with no matching galleries is skipped for the one after it, at most this many in a row. */
const val MAX_SKIPPED_FAVORITED_PAGES = 10

/** Fork: favorite filter state for gallery lists (tap toggles UNFAVORITED_ONLY, long press toggles FAVORITED_ONLY). */
enum class FavoritedFilter {
    ALL,
    UNFAVORITED_ONLY,
    FAVORITED_ONLY,
    ;

    companion object {
        fun of(hideFavorited: Boolean, onlyFavorited: Boolean): FavoritedFilter = when {
            onlyFavorited -> FAVORITED_ONLY
            hideFavorited -> UNFAVORITED_ONLY
            else -> ALL
        }
    }
}

/** The page without the galleries in the cloud favorites (marked on the page) or the local favorites. */
fun GalleryListResult.withoutFavorited() = copy(
    galleryInfoList = galleryInfoList.filterTo(mutableListOf()) { it.favoriteSlot == NOT_FAVORITED },
)

/** The page with only the galleries in the cloud favorites (marked on the page) or the local favorites. */
fun GalleryListResult.onlyFavorited() = copy(
    galleryInfoList = galleryInfoList.filterTo(mutableListOf()) { it.favoriteSlot != NOT_FAVORITED },
)

/** Filters the page according to [filter]. */
fun GalleryListResult.filterByFavorite(filter: FavoritedFilter): GalleryListResult = when (filter) {
    FavoritedFilter.ALL -> this
    FavoritedFilter.UNFAVORITED_ONLY -> withoutFavorited()
    FavoritedFilter.FAVORITED_ONLY -> onlyFavorited()
}
