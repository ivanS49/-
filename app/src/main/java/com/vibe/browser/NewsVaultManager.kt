package com.vibe.browser

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Manages encrypted storage for custom sites, offline saved articles, and RSS feed preferences.
 */
class NewsVaultManager(private val context: Context) {

    data class CustomSite(val id: String, val country: String, val name: String, val url: String)
    data class OfflineArticleMeta(val id: String, val title: String, val url: String, val savedAt: Long, val excerpt: String)
    data class RssSource(val id: String, val name: String, val url: String, val enabled: Boolean = true, val isCustom: Boolean = false)

    companion object {
        private const val PREFS_NAME = "encrypted_news_vault"
        private const val ARTICLES_DIR_NAME = "offline_articles"
        private const val KEY_CUSTOM_SITES = "custom_sites"
        private const val KEY_OFFLINE_ARTICLES = "offline_articles_index"
        private const val KEY_RSS_DISABLED_IDS = "rss_disabled_ids"
        private const val KEY_RSS_CUSTOM_SOURCES = "rss_custom_sources"
        private const val MAX_ARTICLE_CHARS = 200_000

        val DEFAULT_RSS_SOURCES = listOf(
            RssSource("meduza", "Meduza", "https://meduza.io/rss/all", enabled = true, isCustom = false),
            RssSource("bbc_ru", "BBC News (RU)", "https://feeds.bbci.co.uk/russian/rss.xml", enabled = true, isCustom = false),
            RssSource("dw_ru", "Deutsche Welle (RU)", "https://rss.dw.com/xml/rss-ru-all", enabled = true, isCustom = false),
            RssSource("mediazona", "Mediazona", "https://zona.media/rss", enabled = true, isCustom = false),
            RssSource("theins", "The Insider", "https://theins.ru/feed", enabled = true, isCustom = false),
            RssSource("novaya_eu", "Novaya Gazeta EU", "https://novayagazeta.eu/feed/rss", enabled = true, isCustom = false),
            RssSource("guardian", "The Guardian (EN)", "https://www.theguardian.com/world/rss", enabled = false, isCustom = false)
        )
    }

    private val masterKey: MasterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val sharedPreferences: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private val articlesDir: File
        get() = File(context.filesDir, ARTICLES_DIR_NAME).apply { if (!exists()) mkdirs() }

    // --- Custom Sites (Bookmarks) ---

    fun getCustomSites(): List<CustomSite> {
        val raw = sharedPreferences.getString(KEY_CUSTOM_SITES, "[]") ?: "[]"
        val list = mutableListOf<CustomSite>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    CustomSite(
                        id = obj.optString("id"),
                        country = obj.optString("country"),
                        name = obj.optString("name"),
                        url = obj.optString("url")
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun addCustomSite(country: String, name: String, url: String): CustomSite {
        val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val item = CustomSite(
            id = UUID.randomUUID().toString(),
            country = country.trim(),
            name = name.trim(),
            url = normalizedUrl.trim()
        )
        val current = getCustomSites().toMutableList()
        current.add(item)
        saveCustomSites(current)
        return item
    }

    fun removeCustomSite(id: String) {
        val filtered = getCustomSites().filterNot { it.id == id }
        saveCustomSites(filtered)
    }

    private fun saveCustomSites(sites: List<CustomSite>) {
        val arr = JSONArray()
        sites.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("country", s.country)
                put("name", s.name)
                put("url", s.url)
            })
        }
        sharedPreferences.edit().putString(KEY_CUSTOM_SITES, arr.toString()).apply()
    }

    fun getCustomSitesJson(): String {
        return sharedPreferences.getString(KEY_CUSTOM_SITES, "[]") ?: "[]"
    }

    // --- Offline Saved Articles ---

    fun saveArticle(title: String, url: String, plainText: String): OfflineArticleMeta {
        val id = UUID.randomUUID().toString()
        val cappedText = if (plainText.length > MAX_ARTICLE_CHARS) plainText.substring(0, MAX_ARTICLE_CHARS) else plainText
        val cleanTitle = title.trim().ifEmpty { UrlPrivacyHelper.extractHost(url) ?: url }
        val excerptSource = cappedText.replace(Regex("\\s+"), " ").trim()
        val excerpt = if (excerptSource.length > 160) excerptSource.substring(0, 160) + "..." else excerptSource

        val outFile = File(articlesDir, "$id.enc")
        if (outFile.exists()) outFile.delete()

        val encryptedFile = EncryptedFile.Builder(
            context,
            outFile,
            masterKey,
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
        ).build()

        encryptedFile.openFileOutput().use { os ->
            os.write(cappedText.toByteArray(StandardCharsets.UTF_8))
            os.flush()
        }

        val meta = OfflineArticleMeta(
            id = id,
            title = cleanTitle,
            url = url,
            savedAt = System.currentTimeMillis(),
            excerpt = excerpt
        )
        val list = getSavedArticles().toMutableList()
        list.add(0, meta)
        saveArticlesIndex(list)
        return meta
    }

    fun getSavedArticles(): List<OfflineArticleMeta> {
        val raw = sharedPreferences.getString(KEY_OFFLINE_ARTICLES, "[]") ?: "[]"
        val list = mutableListOf<OfflineArticleMeta>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    OfflineArticleMeta(
                        id = obj.optString("id"),
                        title = obj.optString("title"),
                        url = obj.optString("url"),
                        savedAt = obj.optLong("savedAt", 0L),
                        excerpt = obj.optString("excerpt")
                    )
                )
            }
        } catch (_: Exception) {}
        return list.sortedByDescending { it.savedAt }
    }

    fun getSavedArticlesJson(): String {
        val arr = JSONArray()
        getSavedArticles().forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("title", a.title)
                put("url", a.url)
                put("savedAt", a.savedAt)
                put("excerpt", a.excerpt)
            })
        }
        return arr.toString()
    }

    fun readArticleContent(id: String): String? {
        val file = File(articlesDir, "$id.enc")
        if (!file.exists()) return null
        return try {
            val encryptedFile = EncryptedFile.Builder(
                context,
                file,
                masterKey,
                EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
            ).build()
            encryptedFile.openFileInput().use { input ->
                String(input.readBytes(), StandardCharsets.UTF_8)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun deleteArticle(id: String) {
        val remaining = getSavedArticles().filterNot { it.id == id }
        saveArticlesIndex(remaining)
        try {
            val file = File(articlesDir, "$id.enc")
            if (file.exists()) file.delete()
        } catch (_: Exception) {}
    }

    private fun saveArticlesIndex(list: List<OfflineArticleMeta>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("title", a.title)
                put("url", a.url)
                put("savedAt", a.savedAt)
                put("excerpt", a.excerpt)
            })
        }
        sharedPreferences.edit().putString(KEY_OFFLINE_ARTICLES, arr.toString()).apply()
    }

    // --- RSS Sources ---

    private fun getDisabledRssIds(): Set<String> {
        val raw = sharedPreferences.getString(KEY_RSS_DISABLED_IDS, null)
        if (raw == null) {
            val uiLang = LanguageHelper.getSavedLanguage(context)
            return if (uiLang == "ru") setOf("guardian") else emptySet()
        }
        val set = mutableSetOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                set.add(arr.getString(i))
            }
        } catch (_: Exception) {}
        return set
    }

    private fun saveDisabledRssIds(ids: Set<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        sharedPreferences.edit().putString(KEY_RSS_DISABLED_IDS, arr.toString()).apply()
    }

    private fun getCustomRssList(): List<RssSource> {
        val raw = sharedPreferences.getString(KEY_RSS_CUSTOM_SOURCES, "[]") ?: "[]"
        val list = mutableListOf<RssSource>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    RssSource(
                        id = obj.optString("id"),
                        name = obj.optString("name"),
                        url = obj.optString("url"),
                        enabled = obj.optBoolean("enabled", true),
                        isCustom = true
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun saveCustomRssList(list: List<RssSource>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
                put("enabled", s.enabled)
                put("isCustom", true)
            })
        }
        sharedPreferences.edit().putString(KEY_RSS_CUSTOM_SOURCES, arr.toString()).apply()
    }

    fun getRssSources(): List<RssSource> {
        val disabled = getDisabledRssIds()
        val defaults = DEFAULT_RSS_SOURCES.map { src ->
            src.copy(enabled = src.id !in disabled)
        }
        val customs = getCustomRssList().map { src ->
            src.copy(enabled = src.id !in disabled && src.enabled)
        }
        return defaults + customs
    }

    fun toggleRssSource(id: String, enabled: Boolean) {
        val disabled = getDisabledRssIds().toMutableSet()
        if (enabled) {
            disabled.remove(id)
        } else {
            disabled.add(id)
        }
        saveDisabledRssIds(disabled)

        val customs = getCustomRssList().map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        saveCustomRssList(customs)
    }

    fun addCustomRssSource(name: String, url: String): RssSource {
        val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val src = RssSource(
            id = "custom_" + UUID.randomUUID().toString(),
            name = name.trim(),
            url = normalizedUrl.trim(),
            enabled = true,
            isCustom = true
        )
        val customs = getCustomRssList().toMutableList()
        customs.add(src)
        saveCustomRssList(customs)
        return src
    }

    fun removeCustomRssSource(id: String) {
        val remaining = getCustomRssList().filterNot { it.id == id }
        saveCustomRssList(remaining)
    }

    fun getRssSourcesJson(): String {
        val arr = JSONArray()
        getRssSources().forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
                put("enabled", s.enabled)
                put("isCustom", s.isCustom)
            })
        }
        return arr.toString()
    }

    // --- Panic Wipe ---

    fun clearAll() {
        try {
            sharedPreferences.edit().clear().commit()
        } catch (_: Exception) {}
        try {
            val dir = File(context.filesDir, ARTICLES_DIR_NAME)
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        } catch (_: Exception) {}
    }
}
