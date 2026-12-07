package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo

/** Index of Chinese in GalleryInfo.S_LANG_TAGS, the language filter a tap sets. */
const val CHINESE_LANGUAGE_FILTER = 1

/** Fork: sentinel language filter value for excluding Chinese (`-language:chinese`), set by long-pressing "汉". */
const val EXCLUDE_CHINESE_LANGUAGE_FILTER = -2

/** E-Hentai search tag for [language], or null when unfiltered / out of range. */
fun languageSearchTag(language: Int): String? = when {
    language == EXCLUDE_CHINESE_LANGUAGE_FILTER -> "-${GalleryInfo.S_LANG_TAGS[CHINESE_LANGUAGE_FILTER]}"
    language in GalleryInfo.S_LANG_TAGS.indices -> GalleryInfo.S_LANG_TAGS[language]
    else -> null
}

/** A Chinese gallery, by its language tag or else its title; the favorites have no language search, see FavoritesViewModel. */
fun GalleryInfo.isChinese(): Boolean {
    if (simpleLanguage == null) generateSLang()
    return simpleLanguage == GalleryInfo.S_LANGS[CHINESE_LANGUAGE_FILTER]
}

/**
 * Fork: "汉" next to the search bar of the gallery list and favorites. Tap toggles Chinese only
 * ([CHINESE_LANGUAGE_FILTER], `language:chinese`); long press toggles non-Chinese only
 * ([EXCLUDE_CHINESE_LANGUAGE_FILTER], `-language:chinese`, shown as a crossed-out "汉").
 */
@Composable
fun ChineseOnlyButton(
    language: Int,
    onLanguageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    // Off on lists the language filter cannot apply to (what's hot, toplists, image search)
    enabled: Boolean = true,
) {
    val chineseOnly = language == CHINESE_LANGUAGE_FILTER
    val excludeChinese = language == EXCLUDE_CHINESE_LANGUAGE_FILTER
    val checked = chineseOnly || excludeChinese
    val description = stringResource(id = if (excludeChinese) R.string.exclude_chinese else R.string.chinese_only)
    // Fork: on the liquid glass of the search bar, a lens of glass while checked, see GlassToggleButton
    GlassToggleButton(
        checked = checked,
        inverted = excludeChinese,
        onCheckedChange = {
            onLanguageChange(if (checked) -1 else CHINESE_LANGUAGE_FILTER)
        },
        onLongClick = {
            onLanguageChange(if (excludeChinese) -1 else EXCLUDE_CHINESE_LANGUAGE_FILTER)
        },
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        if (excludeChinese) {
            val color = LocalContentColor.current
            Box(
                contentAlignment = Alignment.Center,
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
            ) {
                Text(text = "汉", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        } else {
            Text(text = "汉", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}
