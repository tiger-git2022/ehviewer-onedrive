package com.hippo.ehviewer.ui.main

import android.text.Html
import android.text.TextUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.parseAsHtml
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryComment
import com.hippo.ehviewer.translate.CommentTranslation
import com.hippo.ehviewer.translate.CommentTranslations
import com.hippo.ehviewer.ui.legacy.CoilImageGetter
import com.hippo.ehviewer.ui.legacy.LinkifyTextView
import com.hippo.ehviewer.ui.tools.SelectableSection
import com.hippo.ehviewer.util.ReadableTime

@Composable
fun GalleryCommentCard(
    modifier: Modifier = Modifier,
    comment: GalleryComment,
    onCardClick: () -> Unit,
    onUserClick: () -> Unit,
    onUrlClick: (String) -> Unit,
    maxLines: Int = Int.MAX_VALUE,
    ellipsis: Boolean = false,
    processComment: @Composable (GalleryComment, Html.ImageGetter) -> CharSequence = { c, ig -> c.comment.parseAsHtml(imageGetter = ig) },
    // Fork: the translation of the comment (see translate/CommentTranslations.kt), shown in place of it unless showOriginal
    translation: CommentTranslation? = null,
    showOriginal: Boolean = false,
    onToggleOriginal: () -> Unit = {},
    onRetryTranslation: () -> Unit = {},
    onRetranslate: (() -> Unit)? = null,
    // Fork: a long press, to pick part of the text, see ui/tools/SelectTextDialog.kt
    onCardLongClick: (() -> Unit)? = null,
) = with(comment) {
    val targetUrl = remember { mutableStateOf<String?>(null) }
    val onClick: () -> Unit = {
        targetUrl.value?.also {
            onUrlClick(it)
            targetUrl.value = null
        } ?: onCardClick()
    }
    Card(
        modifier = modifier.clip(CardDefaults.shape).combinedClickable(
            onLongClick = onCardLongClick?.let { longClick ->
                {
                    // A long press on a link is not a tap on it
                    targetUrl.value = null
                    longClick()
                }
            },
            onClick = onClick,
        ),
    ) {
        val margin = dimensionResource(id = com.hippo.ehviewer.R.dimen.keyline_margin)
        Row(
            modifier = Modifier.padding(horizontal = margin, vertical = 8.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ProvideTextStyle(value = MaterialTheme.typography.titleSmall) {
                val userText = if (uploader) stringResource(id = R.string.comment_user_uploader, user.orEmpty()) else user.orEmpty()
                Text(
                    text = userText,
                    modifier = Modifier.clickable(onClick = onUserClick),
                )
                Text(
                    text = ReadableTime.getTimeAgo(time),
                )
            }
        }
        val textColor = LocalContentColor.current.toArgb()
        val linkTextColor = MaterialTheme.colorScheme.primary.toArgb()
        val density = LocalDensity.current
        val windowWidthPx = LocalWindowInfo.current.containerSize.width
        val maxImageWidthPx = with(density) {
            (windowWidthPx - (margin * 4).roundToPx()).coerceAtLeast(120.dp.roundToPx())
        }
        val maxImageHeightPx = with(density) { COMMENT_IMAGE_MAX_HEIGHT.roundToPx() }
        val layoutVersion = remember(comment.id) { mutableIntStateOf(0) }
        val drawVersion = remember(comment.id) { mutableIntStateOf(0) }
        val imageGetter = remember(comment.id, density.density) {
            CoilImageGetter(
                density = density.density,
                maxWidthPx = maxImageWidthPx,
                maxHeightPx = maxImageHeightPx,
            ) { boundsChanged ->
                if (boundsChanged) {
                    layoutVersion.intValue++
                } else {
                    drawVersion.intValue++
                }
            }
        }
        imageGetter.updateLimits(maxImageWidthPx, maxImageHeightPx)
        DisposableEffect(imageGetter) {
            onDispose { imageGetter.dispose() }
        }
        // Fork: the translation as the text of the comment, so the score and the edit time follow it as they do the original;
        // streamed, the translation so far. Images from the original HTML are kept so translated comments never hide them.
        val translated = when (translation) {
            is CommentTranslation.Done -> translation.text
            is CommentTranslation.Pending -> translation.partial?.takeIf { it.isNotBlank() }
            else -> null
        }
        val showingTranslated = translated != null && !showOriginal
        val shown = if (showingTranslated) {
            comment.copy(comment = mergeTranslatedCommentHtml(translated, comment.comment))
        } else {
            comment
        }
        imageGetter.beginParse()
        val commentText = processComment(shown, imageGetter)
        // Fork: a new text view whenever the rendered text (including translations or anthology/favorite badges) or
        // inline image bounds change. Updating view.text in place inside LookaheadScope/LazyColumn leaves lookahead
        // size stale (leaving blank space when text shrinks or clipping/overlapping neighbors when text grows).
        // Pixel-only image loads bump drawVersion instead, invalidating the existing view without recreating it.
        key(commentText.toString(), layoutVersion.intValue) {
            AndroidView(
                factory = { context ->
                    LinkifyTextView(context) { targetUrl.value = it }.apply {
                        setTextColor(textColor)
                        setLinkTextColor(linkTextColor)
                        this.maxLines = maxLines
                        if (ellipsis) ellipsize = TextUtils.TruncateAt.END
                    }
                },
                modifier = Modifier.padding(start = margin, end = margin, bottom = 8.dp),
            ) { view ->
                if (view.currentTextColor != textColor) view.setTextColor(textColor)
                if (view.linkTextColors?.defaultColor != linkTextColor) view.setLinkTextColor(linkTextColor)
                view.applyCommentText(commentText, layoutVersion.intValue, drawVersion.intValue)
            }
        }
        if (translation != null) {
            TranslationLine(
                translation,
                showOriginal,
                onToggleOriginal,
                onRetryTranslation,
                onRetranslate,
                Modifier.padding(start = margin, end = margin, bottom = 10.dp),
            )
        }
    }
}

/** Fork: the text of the comment, and its translation once there is one, to pick part of them in a dialog. */
fun GalleryComment.selectableSections(translation: CommentTranslation?, originalLabel: String, translationLabel: String): List<SelectableSection> {
    val original = comment.parseAsHtml().trim()
    return if (translation is CommentTranslation.Done) {
        listOf(SelectableSection(originalLabel, original), SelectableSection(translationLabel, translation.text.trim()))
    } else {
        listOf(SelectableSection(null, original))
    }
}

private val COMMENT_IMAGE_MAX_HEIGHT = 360.dp

private val COMMENT_IMAGE_HTML_REGEX = Regex(
    """<a\b[^>]*>\s*(?:<img\b[^>]*>\s*)+</a>|<img\b[^>]*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** Fork: plain text of a translation as the HTML of a comment, preserving any images (and image links) from the original. */
internal fun mergeTranslatedCommentHtml(translatedText: String, originalHtml: String): String {
    val base = translatedText.toCommentHtml()
    val images = COMMENT_IMAGE_HTML_REGEX.findAll(originalHtml).map { it.value }.toList()
    if (images.isEmpty()) return base
    return buildString {
        append(base)
        if (base.isNotEmpty()) append("<br>")
        images.forEachIndexed { index, html ->
            if (index > 0) append(' ')
            append(html)
        }
    }
}

private fun String.toCommentHtml(): String = buildString(length) {
    for (ch in this@toCommentHtml) {
        when (ch) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '\'' -> append("&#39;")
            '"' -> append("&quot;")
            '\n' -> append("<br>")
            else -> append(ch)
        }
    }
}

/**
 * Fork: below a translated comment, where it was translated from and a link to the original ("译自 韩语 · 显示原文"),
 * the translation running or failed (with a retry), or left as written (with a translation if wanted). Nothing for a
 * comment in the target language.
 */
@Composable
private fun TranslationLine(
    translation: CommentTranslation,
    showOriginal: Boolean,
    onToggleOriginal: () -> Unit,
    onRetry: () -> Unit,
    onRetranslate: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val language = translation.language?.let { CommentTranslations.languageName(it) }
    val (label, action, onAction) = when (translation) {
        is CommentTranslation.NotNeeded -> return
        is CommentTranslation.Pending -> Triple(
            language?.let { stringResource(R.string.comment_translating_from, it) } ?: stringResource(R.string.comment_translating),
            null,
            null,
        )
        is CommentTranslation.Done -> if (showOriginal) {
            Triple(
                language?.let { stringResource(R.string.comment_original_in, it) } ?: stringResource(R.string.comment_original),
                stringResource(R.string.comment_show_translation),
                onToggleOriginal,
            )
        } else {
            Triple(
                language?.let { stringResource(R.string.comment_translated_from, it) } ?: stringResource(R.string.comment_translated),
                stringResource(R.string.comment_show_original),
                onToggleOriginal,
            )
        }
        is CommentTranslation.Failed -> Triple(stringResource(R.string.comment_translate_failed, translation.message), stringResource(R.string.comment_translate_retry), onRetry)
        // Left as written (a list of contents, names and titles): translated in full if asked
        is CommentTranslation.Kept -> Triple(
            stringResource(if (translation.toc) R.string.comment_kept_toc else R.string.comment_kept_names),
            stringResource(R.string.comment_force_translate),
            onRetranslate,
        )
    }
    val failed = translation is CommentTranslation.Failed
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (action != null && onAction != null) LineAction(action, onAction)
        // A wrong translation (one kept from before too) is asked for again
        if (translation is CommentTranslation.Done && onRetranslate != null) {
            LineAction(stringResource(R.string.comment_retranslate), onRetranslate)
        }
    }
}

@Composable
private fun LineAction(text: String, onClick: () -> Unit) {
    Text(
        text = " · ",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable(onClick = onClick),
    )
}
