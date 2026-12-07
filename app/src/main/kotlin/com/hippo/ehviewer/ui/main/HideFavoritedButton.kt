package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.ui.screen.FavoritedFilter

/**
 * Fork: a heart filter next to "汉" on the search bar of the gallery lists. Tap toggles hiding favorited galleries
 * ([FavoritedFilter.UNFAVORITED_ONLY], crossed-out heart); long press toggles showing only favorited galleries
 * ([FavoritedFilter.FAVORITED_ONLY], solid heart).
 */
@Composable
fun HideFavoritedButton(
    filter: FavoritedFilter,
    onFilterChange: (FavoritedFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onlyFavorited = filter == FavoritedFilter.FAVORITED_ONLY
    // Same look as ChineseOnlyButton: on the liquid glass, a lens of glass while checked, see GlassToggleButton
    GlassToggleButton(
        checked = filter != FavoritedFilter.ALL,
        inverted = onlyFavorited,
        onCheckedChange = {
            val next = if (filter == FavoritedFilter.ALL) FavoritedFilter.UNFAVORITED_ONLY else FavoritedFilter.ALL
            onFilterChange(next)
        },
        onLongClick = {
            val next = if (onlyFavorited) FavoritedFilter.ALL else FavoritedFilter.FAVORITED_ONLY
            onFilterChange(next)
        },
        modifier = modifier,
    ) {
        if (onlyFavorited) {
            Icon(
                imageVector = Icons.Default.Favorite,
                contentDescription = stringResource(id = R.string.favorited_only),
                modifier = Modifier.size(22.dp),
            )
        } else {
            val color = LocalContentColor.current
            Icon(
                imageVector = Icons.Default.FavoriteBorder,
                contentDescription = stringResource(id = R.string.hide_favorited),
                modifier = Modifier.size(22.dp).drawWithContent {
                    drawContent()
                    val inset = 2.dp.toPx()
                    drawLine(
                        color = color,
                        start = Offset(inset, inset),
                        end = Offset(size.width - inset, size.height - inset),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                },
            )
        }
    }
}
