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
package com.hippo.ehviewer.client

import android.content.Context
import androidx.collection.SieveCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import arrow.core.Either
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhApplication.Companion.ktorClient
import com.hippo.ehviewer.R
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.bodyAsUtf8Text
import com.hippo.ehviewer.util.ensureSuccess
import com.hippo.ehviewer.util.utf8
import io.ktor.client.request.prepareGet
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.Source
import kotlinx.io.writeString
import kotlinx.serialization.json.io.encodeToSink
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.tarsin.coroutines.runSuspendCatching
import splitties.init.appCtx

object EhTagDatabase : CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()
    private const val NAMESPACE_PREFIX = "n"
    private const val NOT_FOUND = "\u0000"
    private val PREFIXES = ["-", "~", "tag:", "weak:"]
    private lateinit var tagGroups: Map<String, Map<String, String>>
    private val findTagCache = SieveCache<String, String>(512)
    private val nonCreatorCache = SieveCache<String, Boolean>(512)
    private val updateLock = Mutex()
    var initialized by mutableStateOf(false)

    private fun clearLookupCaches() {
        synchronized(findTagCache) { findTagCache.evictAll() }
        synchronized(nonCreatorCache) { nonCreatorCache.evictAll() }
    }

    fun getTranslation(prefix: String? = NAMESPACE_PREFIX, tag: String?): String? = tagGroups[prefix]?.get(tag)?.trim()?.ifEmpty { null }

    /**
     * Fork: the tag of [namespace] named [name], as the tag itself ("matsuzawa muni") or as its translation ("松沢夢丹");
     * null when the database has none. Handles NFKC/space normalization, reversed two-word romanized names, and alias
     * segments in translations. See anthology/ and wnacg/.
     */
    fun findTag(namespace: TagNamespace, name: String): String? {
        if (!initialized) return null
        val prefix = namespace.prefix ?: return null
        val tags = tagGroups[prefix] ?: return null
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        val cacheKey = "$prefix:${TitleCreators.normalizeSpaces(wanted)}"
        synchronized(findTagCache) { findTagCache[cacheKey] }?.let { cached -> return cached.takeUnless { it == NOT_FOUND } }
        val found = TitleCreators.matchTagMap(tags, wanted)
        synchronized(findTagCache) { findTagCache[cacheKey] = found ?: NOT_FOUND }
        return found
    }

    /**
     * Fork: whether [name] matches a known tag in any non-creator namespace (female, male, mixed, other, language,
     * parody, character, location, reclass). Used when classifying unbracketed 紳士漫畫 tags to avoid misclassifying
     * content tags as artists.
     */
    fun hasNonCreatorTag(name: String): Boolean {
        if (!initialized) return false
        val wanted = name.trim()
        if (wanted.isEmpty()) return false
        val cacheKey = TitleCreators.normalizeSpaces(wanted)
        synchronized(nonCreatorCache) { nonCreatorCache[cacheKey] }?.let { return it }
        val found = TitleCreators.matchesAnyNamespace(tagGroups, TitleCreators.NON_CREATOR_NAMESPACES, wanted)
        synchronized(nonCreatorCache) { nonCreatorCache[cacheKey] = found }
        return found
    }

    // Copied from https://github.com/EhTagTranslation/EhSyringe/blob/c0cf88da04081072492829673aca34380b14dae6/src/plugin/suggest.ts#L37
    // TODO: Optimize
    private val nsScore = mapOf(
        TagNamespace.Location.prefix to 10f,
        TagNamespace.Other.prefix to 10f,
        TagNamespace.Female.prefix to 9f,
        TagNamespace.Male.prefix to 8.5f,
        TagNamespace.Mixed.prefix to 8f,
        TagNamespace.Parody.prefix to 3.3f,
        TagNamespace.Character.prefix to 2.8f,
        TagNamespace.Artist.prefix to 2.5f,
        TagNamespace.Cosplayer.prefix to 2.4f,
        TagNamespace.Group.prefix to 2.2f,
        TagNamespace.Language.prefix to 2f,
    )

    data class Tag(val tag: String, val hint: String?, val score: Float)

    context(_: Context)
    fun suggestion(rawKeyword: String, expectTranslate: Boolean): List<Tag> {
        val keyword = PREFIXES.fold(rawKeyword) { kwd, pfx -> kwd.removePrefix(pfx) }
        if (!initialized || keyword.isEmpty()) return emptyList()
        val translate = expectTranslate && translatable
        val prefix = rawKeyword.dropLast(keyword.length)
        val ns = keyword.substringBefore(':')
        val tag = keyword.drop(ns.length + 1)
        val nsPrefix = TagNamespace.from(ns)?.prefix ?: ns
        val tags = tagGroups[nsPrefix.takeIf { tag.isNotEmpty() && it != NAMESPACE_PREFIX }]
        return if (tags != null) {
            lookup(tags, tag, translate).map { it.copy(tag = "$prefix$nsPrefix:${it.tag}") }
        } else {
            tagGroups.asSequence().flatMap { (nsPrefix, tags) ->
                if (nsPrefix != NAMESPACE_PREFIX) {
                    lookup(tags, keyword, translate).map { it.copy(tag = "$prefix$nsPrefix:${it.tag}", score = it.score / (nsScore[nsPrefix] ?: 1f)) }
                } else {
                    lookup(tags, keyword, translate).map { it.copy(tag = "$prefix${it.tag}:", score = 0f) }
                }
            }
        }.toMutableList().apply { sortBy { it.score } }
    }

    private fun lookup(tags: Map<String, String>, keyword: String, translate: Boolean) = if (translate) {
        tags.asSequence().mapNotNull { (tag, hint) ->
            val score = if (tag.startsWith(keyword, ignoreCase = true)) {
                tag.length
            } else {
                if (tag.indexOf(" $keyword", ignoreCase = true) != -1) {
                    tag.length * 2
                } else {
                    when (hint.indexOf(keyword, ignoreCase = true)) {
                        -1 -> 0
                        0 -> hint.length
                        else -> hint.length * 2
                    }
                }
            }
            if (score != 0) Tag(tag, hint, score.toFloat()) else null
        }
    } else {
        tags.keys.asSequence().mapNotNull { tag ->
            val score = if (tag.startsWith(keyword, ignoreCase = true)) {
                tag.length
            } else {
                if (tag.indexOf(" $keyword", ignoreCase = true) != -1) {
                    tag.length * 2
                } else {
                    0
                }
            }
            if (score != 0) Tag(tag, null, score.toFloat()) else null
        }
    }

    private fun metadata(context: Context): Array<String> = context.resources.getStringArray(R.array.tag_translation_metadata)

    context(ctx: Context)
    val translatable
        get() = ctx.resources.getBoolean(R.bool.tag_translatable)

    private suspend fun fetch(url: String) = ktorClient.prepareGet(url).executeSafely {
        it.status.ensureSuccess()
        it.bodyAsUtf8Text()
    }

    fun launchUpdate() = launch {
        updateLock.withLock {
            runSuspendCatching {
                atomicallyUpdate()
            }.onFailure {
                logcat(it)
            }
        }
    }

    private suspend fun atomicallyUpdate() {
        val (sha1Name, sha1Url, dataName, dataUrl) = metadata(appCtx)
        val workdir = AppConfig.tagTranslationsDir
        val sha1File = workdir / sha1Name
        val dataFile = workdir / dataName

        if (!initialized) {
            Either.catch {
                tagGroups = dataFile.read(Source::parseAs)
                clearLookupCaches()
                initialized = true

                // Perform only one automatic update (on app startup) per day
                val lastModified = Instant.fromEpochMilliseconds(dataFile.metadataOrNull()!!.lastModifiedAtMillis!!)
                if (Clock.System.now() - lastModified < 1.days) return
            }.onLeft {
                logcat(it)
            }
        }

        val currentSha1 = if (initialized) {
            Either.catch { sha1File.utf8() }.getOrNull()
        } else {
            null
        }
        val newSha1 = fetch(sha1Url)
        if (newSha1 == currentSha1) return

        val rawData = fetch(dataUrl)
        tagGroups = json.parseToJsonElement(rawData).jsonObject["data"]!!.jsonArray.associate { e ->
            val data = e.jsonObject
            val namespace = data["namespace"]!!.jsonPrimitive.content
            val prefix = if (namespace == "rows") NAMESPACE_PREFIX else TagNamespace.from(namespace)!!.prefix!!
            prefix to data["data"]!!.jsonObject.mapValues { it.value.jsonObject["name"]!!.jsonPrimitive.content }
        }
        clearLookupCaches()
        initialized = true
        sha1File.write { writeString(newSha1) }
        dataFile.write { json.encodeToSink(tagGroups, this) }
    }
}
