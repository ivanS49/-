package com.vibe.browser

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Displays a decrypted offline article saved in NewsVaultManager.
 */
class OfflineArticleActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ARTICLE_ID = "article_id"
    }

    private lateinit var settingsManager: SettingsManager
    private lateinit var vaultManager: NewsVaultManager
    private var fontSizeSp = 16f

    override fun attachBaseContext(newBase: Context) {
        val lang = LanguageHelper.getSavedLanguage(newBase)
        super.attachBaseContext(LanguageHelper.applyLanguage(newBase, lang))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager(this)
        if (settingsManager.blockScreenshots) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContentView(R.layout.activity_offline_article)

        vaultManager = NewsVaultManager(this)
        val articleId = intent.getStringExtra(EXTRA_ARTICLE_ID) ?: ""
        val meta = vaultManager.getSavedArticles().firstOrNull { it.id == articleId }
        val content = vaultManager.readArticleContent(articleId)

        val btnBack = findViewById<Button>(R.id.btnBack)
        val btnFontMinus = findViewById<Button>(R.id.btnFontMinus)
        val btnFontPlus = findViewById<Button>(R.id.btnFontPlus)
        val btnDelete = findViewById<Button>(R.id.btnDeleteArticle)
        val tvTitle = findViewById<TextView>(R.id.tvArticleTitle)
        val tvMeta = findViewById<TextView>(R.id.tvArticleMeta)
        val tvBody = findViewById<TextView>(R.id.tvArticleBody)

        btnBack.setOnClickListener { finish() }

        if (meta == null || content == null) {
            Toast.makeText(this, getString(R.string.offline_articles_empty), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        tvTitle.text = meta.title
        val dateStr = try {
            SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(meta.savedAt))
        } catch (_: Exception) {
            ""
        }
        tvMeta.text = if (dateStr.isNotEmpty()) "${meta.url}\n$dateStr" else meta.url
        tvBody.text = content

        btnFontMinus.setOnClickListener {
            fontSizeSp = (fontSizeSp - 2f).coerceAtLeast(12f)
            tvBody.textSize = fontSizeSp
        }

        btnFontPlus.setOnClickListener {
            fontSizeSp = (fontSizeSp + 2f).coerceAtMost(28f)
            tvBody.textSize = fontSizeSp
        }

        btnDelete.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.offline_articles_title)
                .setMessage(R.string.offline_article_delete_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    vaultManager.deleteArticle(articleId)
                    Toast.makeText(this, getString(R.string.offline_article_deleted), Toast.LENGTH_SHORT).show()
                    finish()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}
