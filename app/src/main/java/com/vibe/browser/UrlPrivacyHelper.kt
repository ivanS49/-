package com.vibe.browser

import android.net.Uri

/**
 * Provides URL privacy helpers: tracking parameter stripping, domain inspection, and HTTP checks.
 */
object UrlPrivacyHelper {

    private val TRACKING_PARAMS: Set<String> = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "utm_id", "utm_cid", "utm_reader", "utm_name",
        "yclid", "ysclid", "ymclid", "fbclid", "gclid", "dclid",
        "gbraid", "wbraid", "msclkid", "mc_cid", "mc_eid",
        "igshid", "si", "ref_src", "ref_url", "spm",
        "_hsenc", "_hsmi", "vero_id", "oly_enc_id", "oly_anon_id",
        "rb_clickid", "etext", "ttclid", "twclid", "zanpid"
    )

    val TRUSTED_RU_HOSTS: Set<String> = setOf(
        "theins.ru",
        "www.theins.ru"
    )

    /**
     * Strips unambiguous tracking query parameters from HTTP/HTTPS URLs.
     */
    fun stripTrackingParams(rawUrl: String): String {
        if (!rawUrl.contains("?")) return rawUrl
        val lower = rawUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return rawUrl

        return try {
            val uri = Uri.parse(rawUrl)
            val paramNames = uri.queryParameterNames
            if (paramNames.isEmpty()) return rawUrl

            var changed = false
            val builder = uri.buildUpon().clearQuery()
            for (name in paramNames) {
                val lowerName = name.lowercase()
                if (lowerName in TRACKING_PARAMS || lowerName.startsWith("utm_")) {
                    changed = true
                    continue
                }
                val values = uri.getQueryParameters(name)
                if (values.isEmpty()) {
                    builder.appendQueryParameter(name, "")
                } else {
                    for (value in values) {
                        builder.appendQueryParameter(name, value)
                    }
                }
            }
            if (!changed) rawUrl else builder.build().toString()
        } catch (_: Exception) {
            rawUrl
        }
    }

    /**
     * Extracts normalized lowercase host without trailing dot.
     */
    fun extractHost(rawUrl: String): String? {
        return try {
            Uri.parse(rawUrl).host?.lowercase()?.trimEnd('.')
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks whether the host belongs to the .ru TLD.
     */
    fun isRuDomain(rawUrl: String): Boolean {
        val host = extractHost(rawUrl) ?: return false
        return host == "ru" || host.endsWith(".ru")
    }

    /**
     * Returns true when URL uses unencrypted http:// and is not a loopback address.
     */
    fun isInsecureHttp(rawUrl: String): Boolean {
        if (!rawUrl.startsWith("http://", ignoreCase = true)) return false
        val host = extractHost(rawUrl) ?: return false
        return host != "localhost" && host != "127.0.0.1" && host != "[::1]"
    }
}
