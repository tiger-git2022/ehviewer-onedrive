/*
 * Copyright 2015 Hippo Seven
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
package com.hippo.ehviewer.ui.legacy

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.text.Spanned
import android.text.style.DynamicDrawableSpan
import android.text.style.URLSpan
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.text.getSpans

@SuppressLint("ViewConstructor")
class LinkifyTextView(
    context: Context,
    private val onUrlClick: (String) -> Unit,
) : AppCompatTextView(context) {
    private var lastCommentText: CharSequence? = null
    private var lastLayoutVersion = -1
    private var lastDrawVersion = -1
    private val attachedDrawables = ArrayList<CommentImageDrawable>()

    private val drawableCallback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            invalidate()
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            handler?.postAtTime(what, `when`) ?: post(what)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            removeCallbacks(what)
        }
    }

    fun applyCommentText(commentText: CharSequence, layoutVersion: Int, drawVersion: Int) {
        val textChanged = lastCommentText !== commentText
        val layoutChanged = lastLayoutVersion != layoutVersion
        val drawChanged = lastDrawVersion != drawVersion
        if (textChanged || layoutChanged) {
            lastCommentText = commentText
            lastLayoutVersion = layoutVersion
            lastDrawVersion = drawVersion
            text = commentText
            attachImageDrawables(commentText)
            if (layoutChanged) {
                requestLayout()
            }
            invalidate()
        } else if (drawChanged) {
            lastDrawVersion = drawVersion
            attachImageDrawables(commentText)
            invalidate()
        }
    }

    private fun attachImageDrawables(source: CharSequence) {
        detachImageDrawables()
        val spanned = source as? Spanned ?: return
        val spans = spanned.getSpans<DynamicDrawableSpan>(0, spanned.length)
        for (span in spans) {
            val drawable = span.drawable as? CommentImageDrawable ?: continue
            drawable.callback = drawableCallback
            if (isAttachedToWindow) {
                drawable.startAnimationIfNeeded()
            }
            attachedDrawables.add(drawable)
        }
    }

    private fun detachImageDrawables() {
        for (drawable in attachedDrawables) {
            if (drawable.callback === drawableCallback) {
                drawable.callback = null
                drawable.stopAnimation()
            }
        }
        attachedDrawables.clear()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        for (drawable in attachedDrawables) {
            drawable.callback = drawableCallback
            drawable.startAnimationIfNeeded()
        }
    }

    override fun onDetachedFromWindow() {
        detachImageDrawables()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Let the parent or grandparent of TextView to handles click aciton.
        // Otherwise click effect like ripple will not work, and if touch area
        // do not contain a url, the TextView will still get MotionEvent.
        // onTouchEven must be called with MotionEvent.ACTION_DOWN for each touch
        // action on it, so we analyze touched url here.
        if (event.action == MotionEvent.ACTION_DOWN) {
            (text as? Spanned)?.let { text ->
                layout?.let { layout ->
                    val x = event.x + scrollX - totalPaddingLeft
                    val y = event.y + scrollY - totalPaddingTop
                    val line = layout.getLineForVertical(y.toInt())
                    if (x > layout.getLineMax(line)) return@let
                    val off = layout.getOffsetForHorizontal(line, x)
                    val spans = text.getSpans<URLSpan>(off, off)
                    if (spans.isNotEmpty()) {
                        onUrlClick(spans[0].url)
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
