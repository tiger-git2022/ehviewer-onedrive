package com.hippo.ehviewer.restore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.CrystalCard
import com.hippo.ehviewer.ui.main.DEFAULT_RATIO
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.wnacg.isWnacg

// Fork: how a gallery restored from PandaChika shows, see RestoredGalleries

/**
 * The badge on the cover of [gid] when restored, or found by a search on PandaChika: a panda in a triangle on the
 * corner, the top end one, or the top start one when not [atEnd]. A white triangle and a black panda in the light
 * theme, the other way round in the dark one. An album of 紳士漫畫 has the same with "绅" in place of the panda, see
 * wnacg/. The panda or the word sits on the center of the triangle, a third of its sides from the corner.
 */
@Composable
fun RestoredBadge(gid: Long, modifier: Modifier = Modifier, atEnd: Boolean = true) {
    val badged by RestoredGalleries.badged.collectAsState()
    val wnacg = isWnacg(gid)
    if (wnacg || gid in badged) {
        val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val color = if (dark) Color.White else PandaBlack
        Box(modifier.size(CORNER).background(if (dark) DarkCorner else LightCorner, if (atEnd) EndCorner else StartCorner)) {
            val description = stringResource(if (wnacg) R.string.wnacg_badge else R.string.pandachaika_badge)
            val mark = Modifier.align(if (atEnd) Alignment.TopEnd else Alignment.TopStart)
                .padding(top = MARK_INSET, start = if (atEnd) 0.dp else MARK_INSET, end = if (atEnd) MARK_INSET else 0.dp)
                .size(MARK)
                .semantics { contentDescription = description }
            if (wnacg) {
                Box(mark, contentAlignment = Alignment.Center) {
                    // In dp, not sp: the badge keeps its size whatever the size of the text
                    val size = with(LocalDensity.current) { 13.dp.toSp() }
                    Text(
                        text = WNACG_MARK,
                        color = color,
                        style = TextStyle(
                            fontSize = size,
                            lineHeight = size,
                            fontWeight = FontWeight.Black,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else {
                Canvas(modifier = mark) { drawPanda(color) }
            }
        }
    }
}

private const val WNACG_MARK = "绅"
private val CORNER = 34.dp

// The panda or the word, nearer the right angle than the center of the triangle (a third of its sides from the corner),
// away from the long side, a little off the edges
private val MARK = 16.dp
private val MARK_INSET = 2.dp

private val LightCorner = Color(0xB3FFFFFF)
private val DarkCorner = Color(0xB3262626)
private val PandaBlack = Color(0xFF1E1E1E)

// Triangles with their right angle on the top end corner, or the top start one
private val EndCorner = GenericShape { size, direction ->
    if (direction == LayoutDirection.Ltr) corner(size.width, 0f, size) else corner(0f, size.width, size)
}
private val StartCorner = GenericShape { size, direction ->
    if (direction == LayoutDirection.Ltr) corner(0f, size.width, size) else corner(size.width, 0f, size)
}

// The right angle at x = [right] on the top edge, the other ends at x = [other] on the top edge and below the angle
private fun Path.corner(right: Float, other: Float, size: Size) {
    moveTo(other, 0f)
    lineTo(right, 0f)
    lineTo(right, size.height)
    close()
}

// A panda's head in lines of one color, in a box of 24: the ears and the eye patches filled, the face open
private val PandaEars = Path().apply {
    val ears = Path().apply {
        addOval(Rect(Offset(4.8f, 6.2f), 3.6f))
        addOval(Rect(Offset(19.2f, 6.2f), 3.6f))
    }
    op(ears, oval(12f, 13.6f, 9f, 7.7f), PathOperation.Difference)
}
private val PandaEyes = Path().apply {
    addPath(oval(8f, 13.2f, 2.3f, 3.1f, rotation = 42f))
    addPath(oval(16f, 13.2f, 2.3f, 3.1f, rotation = -42f))
}
private val PandaNose = oval(12f, 16.2f, 1.25f, 0.75f)
private val PandaMouth = Path().apply {
    moveTo(12f, 16.7f)
    lineTo(12f, 17.4f)
    moveTo(10.3f, 17.5f)
    quadraticTo(11.15f, 18.8f, 12f, 17.4f)
    quadraticTo(12.85f, 18.8f, 13.7f, 17.5f)
}

private fun oval(cx: Float, cy: Float, rx: Float, ry: Float, rotation: Float = 0f) = Path().apply {
    addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry))
    if (rotation != 0f) {
        transform(
            Matrix().apply {
                translate(cx, cy)
                rotateZ(rotation)
                translate(-cx, -cy)
            },
        )
    }
}

private fun DrawScope.drawPanda(color: Color) = scale(size.minDimension / 24f, pivot = Offset.Zero) {
    drawPath(PandaEars, color)
    drawOval(color, Offset(2.2f, 5.1f), Size(19.6f, 17f), style = Stroke(1.6f))
    drawPath(PandaEyes, color)
    drawPath(PandaNose, color)
    drawPath(PandaMouth, color, style = Stroke(0.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** In the details of a restored gallery: shows backup note and PandaChika preview status/opt-in action. */
fun LazyGridScope.restoredNote(
    previewState: PandaChaikaPreviews.PreviewState = PandaChaikaPreviews.PreviewState.Unavailable,
    remainingOversizedCount: Int = 0,
    onLoadPreviews: () -> Unit = {},
) = item(
    key = "pandachaika",
    span = { GridItemSpan(maxLineSpan) },
    contentType = "pandachaika",
) {
    CrystalCard(modifier = Modifier.fillMaxWidth()) {
        when (previewState) {
            PandaChaikaPreviews.PreviewState.Loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Start,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.pandachaika_preview_loading),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is PandaChaikaPreviews.PreviewState.Ready -> {
                if (!previewState.fromLocal && remainingOversizedCount > 0) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            text = stringResource(
                                R.string.pandachaika_preview_partial_large,
                                remainingOversizedCount,
                                previewState.previews.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FilledTonalButton(onClick = onLoadPreviews) {
                            Text(text = stringResource(R.string.pandachaika_preview_load_large_action))
                        }
                    }
                } else {
                    Text(
                        text = stringResource(
                            if (previewState.fromLocal) R.string.pandachaika_preview_ready_local else R.string.pandachaika_preview_ready_remote,
                        ),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is PandaChaikaPreviews.PreviewState.AllPagesTooLarge -> {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(
                        text = stringResource(
                            R.string.pandachaika_preview_too_large,
                            previewState.pageCount,
                            FileUtils.humanReadableByteCount(previewState.averagePageBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FilledTonalButton(onClick = onLoadPreviews) {
                        Text(text = stringResource(R.string.pandachaika_preview_load_action))
                    }
                }
            }
            PandaChaikaPreviews.PreviewState.Unavailable -> {
                Text(
                    text = stringResource(R.string.pandachaika_restored_note),
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** Placeholder cell in the detail preview grid for a single PandaChika image exceeding 2 MiB; tap to load on demand. */
@Composable
fun OversizedPandaPreviewItem(
    position: Int,
    sizeBytes: Long,
    onLoadClick: () -> Unit,
) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    CrystalCard(
        onClick = onLoadClick,
        modifier = Modifier.aspectRatio(DEFAULT_RATIO),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.pandachaika_preview_page_too_large, FileUtils.humanReadableByteCount(sizeBytes)),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.pandachaika_preview_tap_to_load),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
        }
    }
    Text(text = "${position + 1}")
}
