package com.vibe.browser

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Fetches and parses RSS 2.0 and Atom feeds over the active VPN network.
 */
object RssFeedManager {

    data class RssItem(
        val title: String,
        val link: String,
        val sourceName: String,
        val pubDateStr: String,
        val timestamp: Long,
        val summary: String
    )

    private const val CONNECT_TIMEOUT_MS = 7000
    private const val READ_TIMEOUT_MS = 7000
    private const val MAX_ITEMS_PER_FEED = 15
    private const val MAX_TOTAL_ITEMS = 60
    private const val NEUTRAL_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:122.0) Gecko/20100101 Firefox/122.0"

    suspend fun fetchAllFeeds(
        sources: List<NewsVaultManager.RssSource>,
        stripTracking: Boolean
    ): List<RssItem> = withContext(Dispatchers.IO) {
        val enabledSources = sources.filter { it.enabled }
        if (enabledSources.isEmpty()) return@withContext emptyList()

        val allItems = coroutineScope {
            enabledSources.map { source ->
                async {
                    try {
                        fetchSingleFeed(source, stripTracking)
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        allItems.sortedByDescending { it.timestamp }.take(MAX_TOTAL_ITEMS)
    }

    private fun fetchSingleFeed(
        source: NewsVaultManager.RssSource,
        stripTracking: Boolean
    ): List<RssItem> {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(source.url)
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", NEUTRAL_USER_AGENT)
                setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
            }
            if (conn.responseCode !in 200..299) {
                return emptyList()
            }
            conn.inputStream.use { stream ->
                parseXmlFeed(stream, source.name, stripTracking)
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseXmlFeed(
        inputStream: InputStream,
        sourceName: String,
        stripTracking: Boolean
    ): List<RssItem> {
        val items = mutableListOf<RssItem>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, null)

        var eventType = parser.eventType
        var insideItem = false
        var isAtom = false
        var title = ""
        var link = ""
        var pubDate = ""
        var summary = ""

        while (eventType != XmlPullParser.END_DOCUMENT && items.size < MAX_ITEMS_PER_FEED) {
            val tagName = parser.name?.lowercase() ?: ""
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (tagName) {
                        "feed" -> isAtom = true
                        "item", "entry" -> {
                            insideItem = true
                            title = ""
                            link = ""
                            pubDate = ""
                            summary = ""
                        }
                        "title" -> if (insideItem) title = safeNextText(parser)
                        "link" -> if (insideItem) {
                            val href = parser.getAttributeValue(null, "href")
                            if (!href.isNullOrBlank()) {
                                val rel = parser.getAttributeValue(null, "rel")
                                if (link.isEmpty() || rel == "alternate" || rel == null) {
                                    link = href.trim()
                                }
                            } else if (!isAtom) {
                                val textLink = safeNextText(parser)
                                if (textLink.isNotBlank()) link = textLink.trim()
                            }
                        }
                        "pubdate", "published", "updated", "dc:date" -> if (insideItem && pubDate.isEmpty()) {
                            pubDate = safeNextText(parser)
                        }
                        "description", "summary", "content", "content:encoded" -> if (insideItem && summary.isEmpty()) {
                            summary = safeNextText(parser)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (insideItem && (tagName == "item" || tagName == "entry")) {
                        insideItem = false
                        val cleanTitle = cleanHtml(title)
                        val rawLink = link.trim()
                        if (cleanTitle.isNotEmpty() && rawLink.startsWith("http")) {
                            val finalLink = if (stripTracking) UrlPrivacyHelper.stripTrackingParams(rawLink) else rawLink
                            val ts = parseDateToMillis(pubDate)
                            val cleanSum = cleanHtml(summary).let {
                                if (it.length > 180) it.substring(0, 180) + "..." else it
                            }
                            items.add(
                                RssItem(
                                    title = cleanTitle,
                                    link = finalLink,
                                    sourceName = sourceName,
                                    pubDateStr = formatShortDate(ts, pubDate),
                                    timestamp = ts,
                                    summary = cleanSum
                                )
                            )
                        }
                    }
                }
            }
            eventType = parser.next()
        }
        return items
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return try {
            parser.nextText()?.trim() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun cleanHtml(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(Regex("<[^>]*>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseDateToMillis(dateStr: String): Long {
        if (dateStr.isBlank()) return 0L
        val cleaned = dateStr.trim()
        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "dd MMM yyyy HH:mm:ss Z",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val parsed = sdf.parse(cleaned)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {}
        }
        return 0L
    }

    private fun formatShortDate(ts: Long, fallback: String): String {
        if (ts > 0L) {
            return try {
                val sdf = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
                sdf.format(java.util.Date(ts))
            } catch (_: Exception) {
                fallback
            }
        }
        return fallback.take(16)
    }

    fun itemsToJson(items: List<RssItem>): String {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(JSONObject().apply {
                put("title", item.title)
                put("link", item.link)
                put("sourceName", item.sourceName)
                put("pubDateStr", item.pubDateStr)
                put("timestamp", item.timestamp)
                put("summary", item.summary)
            })
        }
        return arr.toString()
    }
}
