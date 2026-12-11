package com.vibe.browser

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.NavigationDelegate
import org.mozilla.geckoview.GeckoSession.ProgressDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        @Volatile
        private var sRuntime: GeckoRuntime? = null

        @Volatile
        private var sExtensionPort: WebExtension.Port? = null

        @Volatile
        private var onArticleExtractedCallback: ((String, String, String) -> Unit)? = null

        private fun buildExtensionConfigJson(sm: SettingsManager): JSONObject {
            return JSONObject().apply {
                put("slow3g", sm.slow3g)
                put("slow3gDelay", sm.slow3gDelay)
                put("blockWebRtc", sm.blockWebRtc)
                put("antiFingerprinting", sm.antiFingerprinting)
                put("emulateScreen", sm.emulateScreen)
                put("emulatedResolution", sm.emulatedResolution)
                put("adBlockEnabled", sm.adBlockEnabled)
                put("stripTrackingParams", sm.stripTrackingParams)
            }
        }

        fun updateThrottlingConfig(context: Context) {
            val sm = SettingsManager(context)
            val json = buildExtensionConfigJson(sm)
            sExtensionPort?.let { port ->
                try {
                    port.postMessage(json)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        fun requestArticleExtraction(): Boolean {
            val port = sExtensionPort ?: return false
            return try {
                port.postMessage(JSONObject().apply { put("action", "extractArticle") })
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }

        private fun setupExtensionCommunication(extension: WebExtension, context: Context) {
            extension.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    sExtensionPort = port
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, p: WebExtension.Port) {
                            if (message is JSONObject && message.optString("type") == "articleExtracted") {
                                val title = message.optString("title", "")
                                val url = message.optString("url", "")
                                val text = message.optString("text", "")
                                onArticleExtractedCallback?.invoke(title, url, text)
                                return
                            }
                            val sm = SettingsManager(context)
                            val resp = buildExtensionConfigJson(sm)
                            try {
                                p.postMessage(resp)
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }

                        override fun onDisconnect(p: WebExtension.Port) {
                            if (sExtensionPort == p) {
                                sExtensionPort = null
                            }
                        }
                    })

                    val sm = SettingsManager(context)
                    val initialConfig = buildExtensionConfigJson(sm)
                    try {
                        port.postMessage(initialConfig)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                override fun onMessage(
                    nativeApp: String,
                    message: Any,
                    sender: WebExtension.MessageSender
                ): GeckoResult<Any>? {
                    val sm = SettingsManager(context)
                    return GeckoResult.fromValue(buildExtensionConfigJson(sm))
                }
            }, "browser")
        }

        fun getOrCreateRuntime(context: Context): GeckoRuntime {
            return sRuntime ?: synchronized(this) {
                sRuntime ?: run {
                    val settingsBuilder = GeckoRuntimeSettings.Builder()
                        .aboutConfigEnabled(false)

                    val settingsManager = SettingsManager(context)
                    settingsManager.updateGeckoConfig(context)
                    val configFile = File(context.filesDir, "geckoview-config.yaml")
                    if (configFile.exists()) {
                        settingsBuilder.configFilePath(configFile.absolutePath)
                    }

                    GeckoRuntime.create(context.applicationContext, settingsBuilder.build()).also { runtime ->
                        sRuntime = runtime
                        try {
                            runtime.webExtensionController.ensureBuiltIn(
                                "resource://android/assets/webrtc_shield/",
                                "webrtc-shield@llm.local"
                            ).accept({ extension ->
                                if (extension != null) {
                                    setupExtensionCommunication(extension, context.applicationContext)
                                }
                            }, { throwable ->
                                throwable?.printStackTrace()
                            })
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
        }
    }

    private lateinit var geckoView: GeckoView
    private lateinit var vpnWarningLayout: LinearLayout
    private lateinit var urlEditText: EditText
    private lateinit var ivSecurityLock: ImageView
    private lateinit var btnReload: ImageButton
    private lateinit var btnReader: ImageButton
    private lateinit var btnMenu: ImageButton
    private lateinit var pageProgressBar: ProgressBar
    private lateinit var findInPageBar: LinearLayout
    private lateinit var editFindQuery: EditText
    private lateinit var tvFindCount: TextView

    private var geckoRuntime: GeckoRuntime? = null
    private val sessions = mutableListOf<GeckoSession>()
    private val sessionUrls = mutableMapOf<GeckoSession, String>()
    private var currentSessionIndex = -1

    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var networkCallback: ConnectivityManager.NetworkCallback
    private lateinit var settingsManager: SettingsManager
    private lateinit var newsVaultManager: NewsVaultManager

    private var isNavigatingToInternalActivity = false
    private var isPageLoading = false
    private var isReaderModeActive = false
    private var currentPageUrl = ""
    private var lastSecurityInfo: ProgressDelegate.SecurityInformation? = null
    private val dismissedRuHostsThisSession = mutableSetOf<String>()
    private val httpAllowedHostsThisSession = mutableSetOf<String>()
    private var isRuDialogShowing = false
    private var cachedRssItemsJson: String? = null
    private var isOfflineExtractionPending = false
    private val rssScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun attachBaseContext(newBase: Context) {
        val lang = LanguageHelper.getSavedLanguage(newBase)
        super.attachBaseContext(LanguageHelper.applyLanguage(newBase, lang))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsManager = SettingsManager(this)
        newsVaultManager = NewsVaultManager(this)
        applySecurityFlags()

        setContentView(R.layout.activity_main)

        geckoView = findViewById(R.id.geckoView)
        vpnWarningLayout = findViewById(R.id.vpnWarningLayout)
        urlEditText = findViewById(R.id.urlEditText)
        ivSecurityLock = findViewById(R.id.ivSecurityLock)
        btnReload = findViewById(R.id.btnReload)
        btnReader = findViewById(R.id.btnReader)
        btnMenu = findViewById(R.id.btnMenu)
        pageProgressBar = findViewById(R.id.pageProgressBar)
        findInPageBar = findViewById(R.id.findInPageBar)
        editFindQuery = findViewById(R.id.editFindQuery)
        tvFindCount = findViewById(R.id.tvFindCount)

        IncognitoKeyboardHelper.apply(urlEditText)
        IncognitoKeyboardHelper.apply(editFindQuery)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener {
            sessions.getOrNull(currentSessionIndex)?.goBack()
        }

        findViewById<ImageButton>(R.id.btnForward).setOnClickListener {
            sessions.getOrNull(currentSessionIndex)?.goForward()
        }

        btnReload.setOnClickListener {
            val session = sessions.getOrNull(currentSessionIndex) ?: return@setOnClickListener
            if (isPageLoading) {
                session.stop()
            } else {
                session.reload()
            }
        }

        btnReader.setOnClickListener {
            toggleReaderMode()
        }

        ivSecurityLock.setOnClickListener {
            showSecurityInfoDialog()
        }

        btnMenu.setOnClickListener {
            showBrowserMenu()
        }

        findViewById<Button>(R.id.btnOfflineVaultFromVpn).setOnClickListener {
            showOfflineArticlesDialog()
        }

        setupFindInPageBar()

        urlEditText.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                var input = urlEditText.text.toString().trim()
                if (input.isNotEmpty()) {
                    var targetUrl = if (!input.startsWith("http://") && !input.startsWith("https://") && !input.startsWith("resource://")) {
                        if (input.contains(".") && !input.contains(" ")) {
                            "https://$input"
                        } else {
                            "https://duckduckgo.com/?q=" + URLEncoder.encode(input, "UTF-8")
                        }
                    } else {
                        input
                    }
                    if (settingsManager.stripTrackingParams) {
                        targetUrl = UrlPrivacyHelper.stripTrackingParams(targetUrl)
                    }
                    loadUrl(targetUrl)
                }
                true
            } else {
                false
            }
        }

        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        setupNetworkCallback()
        checkVpnAndInitialize()
    }

    private fun setupFindInPageBar() {
        val btnPrev = findViewById<ImageButton>(R.id.btnFindPrev)
        val btnNext = findViewById<ImageButton>(R.id.btnFindNext)
        val btnClose = findViewById<ImageButton>(R.id.btnFindClose)

        editFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                if (query.isEmpty()) {
                    sessions.getOrNull(currentSessionIndex)?.finder?.clear()
                    tvFindCount.text = "0/0"
                } else {
                    performFindInPage(query, GeckoSession.FINDER_FIND_FORWARD)
                }
            }
        })

        editFindQuery.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                val query = editFindQuery.text.toString()
                if (query.isNotEmpty()) {
                    performFindInPage(query, GeckoSession.FINDER_FIND_FORWARD)
                }
                true
            } else {
                false
            }
        }

        btnNext.setOnClickListener {
            val query = editFindQuery.text.toString()
            if (query.isNotEmpty()) {
                performFindInPage(query, GeckoSession.FINDER_FIND_FORWARD)
            }
        }

        btnPrev.setOnClickListener {
            val query = editFindQuery.text.toString()
            if (query.isNotEmpty()) {
                performFindInPage(query, GeckoSession.FINDER_FIND_BACKWARDS)
            }
        }

        btnClose.setOnClickListener {
            findInPageBar.visibility = View.GONE
            editFindQuery.setText("")
            tvFindCount.text = "0/0"
            sessions.getOrNull(currentSessionIndex)?.finder?.clear()
        }
    }

    private fun performFindInPage(query: String, directionFlag: Int) {
        val session = sessions.getOrNull(currentSessionIndex) ?: return
        val flags = directionFlag or GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        session.finder.find(query, flags).accept({ result ->
            runOnUiThread {
                if (result != null && result.total > 0) {
                    tvFindCount.text = "${result.current}/${result.total}"
                } else {
                    tvFindCount.text = "0/0"
                }
            }
        }, { _ ->
            runOnUiThread { tvFindCount.text = "0/0" }
        })
    }

    private fun updateSecurityLockUi(url: String, secInfo: ProgressDelegate.SecurityInformation?) {
        if (url.isEmpty() || url.startsWith("resource://")) {
            ivSecurityLock.setColorFilter(Color.parseColor("#999999"))
            return
        }
        val isHttps = url.startsWith("https://", ignoreCase = true)
        val verified = secInfo?.isSecure ?: isHttps
        when {
            isHttps && verified -> ivSecurityLock.setColorFilter(Color.parseColor("#4CAF50"))
            url.startsWith("http://", ignoreCase = true) -> ivSecurityLock.setColorFilter(Color.parseColor("#FF5252"))
            else -> ivSecurityLock.setColorFilter(Color.parseColor("#FFC107"))
        }
    }

    private fun showSecurityInfoDialog() {
        val msg = when {
            currentPageUrl.isEmpty() || currentPageUrl.startsWith("resource://") ->
                getString(R.string.https_status_internal)
            currentPageUrl.startsWith("https://", ignoreCase = true) ->
                getString(R.string.https_status_secure)
            else ->
                getString(R.string.https_status_insecure)
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun showBrowserMenu() {
        val popup = androidx.appcompat.widget.PopupMenu(this, btnMenu)
        val savedCount = newsVaultManager.getSavedArticles().size

        popup.menu.add(0, 1, 0, getString(R.string.menu_tabs) + " (${sessions.size})")
        popup.menu.add(0, 9, 1, getString(R.string.menu_find_in_page))
        popup.menu.add(0, 8, 2, getString(R.string.menu_reader))
        popup.menu.add(0, 10, 3, getString(R.string.menu_save_offline))
        popup.menu.add(0, 11, 4, getString(R.string.menu_offline_articles) + " ($savedCount)")
        popup.menu.add(0, 2, 5, if (settingsManager.disableJs) getString(R.string.menu_js_off) else getString(R.string.menu_js_on))
        popup.menu.add(0, 3, 6, if (settingsManager.isDesktopMode) getString(R.string.menu_desktop_on) else getString(R.string.menu_desktop_off))
        popup.menu.add(0, 4, 7, getString(R.string.menu_home))
        popup.menu.add(0, 5, 8, getString(R.string.menu_copy))
        popup.menu.add(0, 6, 9, getString(R.string.menu_panic))
        popup.menu.add(0, 7, 10, getString(R.string.menu_settings))

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showTabsDialog()
                9 -> {
                    if (findInPageBar.visibility == View.VISIBLE) {
                        findInPageBar.visibility = View.GONE
                        sessions.getOrNull(currentSessionIndex)?.finder?.clear()
                    } else {
                        findInPageBar.visibility = View.VISIBLE
                        editFindQuery.requestFocus()
                    }
                }
                8 -> toggleReaderMode()
                10 -> saveCurrentArticleOffline()
                11 -> showOfflineArticlesDialog()
                2 -> {
                    settingsManager.disableJs = !settingsManager.disableJs
                    sessions.getOrNull(currentSessionIndex)?.settings?.allowJavascript = !settingsManager.disableJs
                    sessions.getOrNull(currentSessionIndex)?.reload()
                    Toast.makeText(this, if (settingsManager.disableJs) "JS Disabled" else "JS Enabled", Toast.LENGTH_SHORT).show()
                }
                3 -> {
                    settingsManager.isDesktopMode = !settingsManager.isDesktopMode
                    val session = sessions.getOrNull(currentSessionIndex)
                    val desktopUa = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                    session?.settings?.apply {
                        userAgentMode = if (settingsManager.isDesktopMode) {
                            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                        } else {
                            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                        }
                        viewportMode = if (settingsManager.isDesktopMode) {
                            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                        } else {
                            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                        }
                        userAgentOverride = if (settingsManager.isDesktopMode) desktopUa else settingsManager.customUserAgent
                    }
                    session?.reload()
                }
                4 -> loadUrl("resource://android/assets/startpage.html")
                5 -> {
                    val raw = urlEditText.text.toString()
                    val clean = if (settingsManager.stripTrackingParams) UrlPrivacyHelper.stripTrackingParams(raw) else raw
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("URL", clean)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(this, getString(R.string.url_copied_clean), Toast.LENGTH_SHORT).show()
                }
                6 -> performPanicWipe()
                7 -> {
                    isNavigatingToInternalActivity = true
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            true
        }
        popup.show()
    }

    private fun performPanicWipe() {
        newsVaultManager.clearAll()
        cachedRssItemsJson = null
        dismissedRuHostsThisSession.clear()
        httpAllowedHostsThisSession.clear()
        try {
            geckoRuntime?.storageController?.clearData(StorageController.ClearFlags.ALL)
        } catch (_: Exception) {}
        destroyAllSessions()
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
        System.exit(0)
    }

    private fun saveCurrentArticleOffline() {
        if (currentPageUrl.isEmpty() || currentPageUrl.startsWith("resource://")) {
            Toast.makeText(this, getString(R.string.offline_article_save_failed), Toast.LENGTH_SHORT).show()
            return
        }
        isOfflineExtractionPending = true
        onArticleExtractedCallback = { title, url, text ->
            runOnUiThread {
                isOfflineExtractionPending = false
                onArticleExtractedCallback = null
                val cleanUrl = if (url.isNotEmpty()) url else currentPageUrl
                if (text.isBlank()) {
                    Toast.makeText(this, getString(R.string.offline_article_save_failed), Toast.LENGTH_SHORT).show()
                } else {
                    try {
                        newsVaultManager.saveArticle(title, cleanUrl, text)
                        Toast.makeText(this, getString(R.string.offline_article_saved), Toast.LENGTH_SHORT).show()
                        if (currentPageUrl.contains("startpage.html")) {
                            pushVaultDataToStartpage(sessions.getOrNull(currentSessionIndex))
                        }
                    } catch (_: Exception) {
                        Toast.makeText(this, getString(R.string.offline_article_save_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        val sent = requestArticleExtraction()
        if (!sent) {
            isOfflineExtractionPending = false
            onArticleExtractedCallback = null
            Toast.makeText(this, getString(R.string.offline_article_save_failed), Toast.LENGTH_SHORT).show()
            return
        }

        geckoView.postDelayed({
            if (isOfflineExtractionPending) {
                isOfflineExtractionPending = false
                onArticleExtractedCallback = null
                Toast.makeText(this, getString(R.string.offline_article_save_failed), Toast.LENGTH_SHORT).show()
            }
        }, 4000)
    }

    private fun showOfflineArticlesDialog() {
        val articles = newsVaultManager.getSavedArticles()
        if (articles.isEmpty()) {
            Toast.makeText(this, getString(R.string.offline_articles_empty), Toast.LENGTH_SHORT).show()
            return
        }
        val sdf = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        val labels = articles.map { meta ->
            val dateStr = try { sdf.format(Date(meta.savedAt)) } catch (_: Exception) { "" }
            "${meta.title} ($dateStr)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.offline_articles_title))
            .setItems(labels) { _, which ->
                val chosen = articles[which]
                isNavigatingToInternalActivity = true
                val intent = Intent(this, OfflineArticleActivity::class.java).apply {
                    putExtra(OfflineArticleActivity.EXTRA_ARTICLE_ID, chosen.id)
                }
                startActivity(intent)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showTabsDialog() {
        val titles = sessions.mapIndexed { idx, _ -> getString(R.string.tab_title, idx + 1) }.toMutableList()
        titles.add(getString(R.string.tab_new))

        android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.tabs_title, sessions.size))
            .setItems(titles.toTypedArray()) { _, which ->
                if (which == sessions.size) {
                    createNewTab()
                } else {
                    switchToSession(which)
                }
            }
            .setPositiveButton(getString(R.string.tab_close_current)) { _, _ ->
                if (sessions.isNotEmpty()) {
                    val s = sessions.removeAt(currentSessionIndex)
                    sessionUrls.remove(s)
                    try { s.close() } catch (_: Exception) {}
                    if (sessions.isEmpty()) {
                        createNewTab()
                    } else {
                        switchToSession(0.coerceAtMost(sessions.size - 1))
                    }
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun toggleReaderMode() {
        val session = sessions.getOrNull(currentSessionIndex) ?: return
        if (currentPageUrl.startsWith("resource://")) return

        val js = """
            javascript:(function(){
                var existing = document.getElementById('vibe-reader-overlay');
                if (existing) {
                    existing.parentNode.removeChild(existing);
                    return;
                }
                var h1El = document.querySelector('article h1, main h1, h1');
                var titleText = (h1El && h1El.innerText) ? h1El.innerText.trim() : (document.title || '');
                var container = document.querySelector('article, [role="main"], main, .article, .post-content, .article__body, .entry-content');
                if (!container) {
                    var best = document.body;
                    var maxLen = 0;
                    var candidates = document.querySelectorAll('div, section');
                    for (var i = 0; i < candidates.length; i++) {
                        var ps = candidates[i].querySelectorAll('p');
                        if (ps.length >= 2) {
                            var len = (candidates[i].innerText || '').length;
                            if (len > maxLen) { maxLen = len; best = candidates[i]; }
                        }
                    }
                    container = best || document.body;
                }
                var overlay = document.createElement('div');
                overlay.id = 'vibe-reader-overlay';
                overlay.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:#121212;color:#e0e0e0;overflow-y:auto;padding:20px 18px 60px 18px;font-family:Georgia,serif;line-height:1.65;';

                var toolbar = document.createElement('div');
                toolbar.style.cssText = 'display:flex;justify-content:space-between;align-items:center;max-width:760px;margin:0 auto 18px auto;padding-bottom:10px;border-bottom:1px solid #2c2c2c;font-family:sans-serif;';

                var controls = document.createElement('div');
                controls.style.cssText = 'display:flex;gap:8px;';
                var fontSize = 18;
                var themeIdx = 0;
                var themes = [
                    { bg: '#121212', fg: '#e0e0e0', name: 'Dark' },
                    { bg: '#f4ecd8', fg: '#3b2e1e', name: 'Sepia' },
                    { bg: '#000000', fg: '#d6d6d6', name: 'AMOLED' }
                ];

                function makeBtn(label) {
                    var b = document.createElement('button');
                    b.textContent = label;
                    b.style.cssText = 'background:#2b2b2b;color:#fff;border:1px solid #444;border-radius:6px;padding:6px 12px;font-size:14px;cursor:pointer;';
                    return b;
                }

                var btnMinus = makeBtn('A-');
                var btnPlus = makeBtn('A+');
                var btnTheme = makeBtn('Theme');
                var btnClose = makeBtn('X');
                btnClose.style.background = '#8b0000';

                var bodyWrap = document.createElement('div');
                bodyWrap.style.cssText = 'max-width:760px;margin:0 auto;font-size:18px;';

                btnMinus.onclick = function() { fontSize = Math.max(13, fontSize - 2); bodyWrap.style.fontSize = fontSize + 'px'; };
                btnPlus.onclick = function() { fontSize = Math.min(28, fontSize + 2); bodyWrap.style.fontSize = fontSize + 'px'; };
                btnTheme.onclick = function() {
                    themeIdx = (themeIdx + 1) % themes.length;
                    overlay.style.background = themes[themeIdx].bg;
                    overlay.style.color = themes[themeIdx].fg;
                };
                btnClose.onclick = function() {
                    if (overlay.parentNode) overlay.parentNode.removeChild(overlay);
                };

                controls.appendChild(btnMinus);
                controls.appendChild(btnPlus);
                controls.appendChild(btnTheme);
                toolbar.appendChild(controls);
                toolbar.appendChild(btnClose);
                overlay.appendChild(toolbar);

                var h = document.createElement('h1');
                h.textContent = titleText;
                h.style.cssText = 'font-size:1.5em;line-height:1.25;margin:0 0 16px 0;font-family:sans-serif;';
                bodyWrap.appendChild(h);

                var nodes = container.querySelectorAll('h2, h3, h4, p, li, blockquote');
                var added = 0;
                for (var j = 0; j < nodes.length; j++) {
                    var n = nodes[j];
                    if (n.closest && n.closest('nav, footer, aside, .ad, .ads, .banner, .popup, .comments')) continue;
                    var t = (n.innerText || '').trim();
                    if (t.length < 3 || t === titleText) continue;
                    var el = document.createElement(n.tagName.toLowerCase() === 'li' ? 'p' : n.tagName.toLowerCase());
                    el.textContent = (n.tagName.toLowerCase() === 'li' ? '• ' : '') + t;
                    el.style.cssText = 'margin:0 0 14px 0;';
                    if (n.tagName.toLowerCase() === 'blockquote') {
                        el.style.cssText = 'margin:0 0 14px 0;padding-left:12px;border-left:3px solid #4CAF50;opacity:0.9;';
                    }
                    bodyWrap.appendChild(el);
                    added++;
                }
                if (added === 0) {
                    var fallbackP = document.createElement('p');
                    fallbackP.textContent = (container.innerText || '').trim();
                    bodyWrap.appendChild(fallbackP);
                }

                overlay.appendChild(bodyWrap);
                document.body.appendChild(overlay);
            })();
        """.trimIndent()

        isReaderModeActive = !isReaderModeActive
        btnReader.setColorFilter(
            if (isReaderModeActive) Color.parseColor("#4CAF50") else Color.parseColor("#CCCCCC")
        )
        session.loadUri(js)
    }

    private fun applySecurityFlags() {
        if (settingsManager.blockScreenshots) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onResume() {
        super.onResume()
        isNavigatingToInternalActivity = false
        applySecurityFlags()
        updateThrottlingConfig(this)
        if (currentPageUrl.contains("startpage.html")) {
            pushVaultDataToStartpage(sessions.getOrNull(currentSessionIndex))
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isNavigatingToInternalActivity) {
            destroyAllSessions()
            finish()
        }
    }

    override fun onBackPressed() {
        if (findInPageBar.visibility == View.VISIBLE) {
            findInPageBar.visibility = View.GONE
            sessions.getOrNull(currentSessionIndex)?.finder?.clear()
            return
        }
        if (currentSessionIndex >= 0 && currentSessionIndex < sessions.size) {
            sessions[currentSessionIndex].goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun setupNetworkCallback() {
        val request = NetworkRequest.Builder().build()
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { checkVpnAndInitialize() }
            }
            override fun onLost(network: Network) {
                runOnUiThread { checkVpnAndInitialize() }
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                runOnUiThread { checkVpnAndInitialize() }
            }
        }
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    private fun isVpnActive(): Boolean {
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun checkVpnAndInitialize() {
        if (isVpnActive()) {
            vpnWarningLayout.visibility = View.GONE
            geckoView.visibility = View.VISIBLE
            if (geckoRuntime == null) {
                initializeGeckoRuntime()
            }
            if (sessions.isEmpty()) {
                createNewTab("resource://android/assets/startpage.html")
            }
        } else {
            vpnWarningLayout.visibility = View.VISIBLE
            geckoView.visibility = View.GONE
            destroyAllSessions()
        }
    }

    private fun initializeGeckoRuntime() {
        geckoRuntime = getOrCreateRuntime(this)
    }

    private fun pushVaultDataToStartpage(session: GeckoSession?) {
        if (session == null) return
        try {
            val payload = JSONObject().apply {
                put("customSites", org.json.JSONArray(newsVaultManager.getCustomSitesJson()))
                put("rssSources", org.json.JSONArray(newsVaultManager.getRssSourcesJson()))
                put("offlineArticles", org.json.JSONArray(newsVaultManager.getSavedArticlesJson()))
            }.toString()
            val b64 = Base64.encodeToString(payload.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
            session.loadUri("javascript:if(window.onNativeVaultData){window.onNativeVaultData('$b64');}")
        } catch (_: Exception) {}
    }

    private fun pushRssDataToStartpage(session: GeckoSession?, loading: Boolean, itemsJson: String, error: String = "") {
        if (session == null) return
        try {
            val payload = JSONObject().apply {
                put("loading", loading)
                put("items", org.json.JSONArray(itemsJson))
                put("error", error)
            }.toString()
            val b64 = Base64.encodeToString(payload.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
            session.loadUri("javascript:if(window.onNativeRssData){window.onNativeRssData('$b64');}")
        } catch (_: Exception) {}
    }

    private fun refreshRssFeed(session: GeckoSession?, force: Boolean) {
        if (!force && cachedRssItemsJson != null) {
            pushRssDataToStartpage(session, loading = false, itemsJson = cachedRssItemsJson!!)
            return
        }
        pushRssDataToStartpage(session, loading = true, itemsJson = "[]")
        val sources = newsVaultManager.getRssSources()
        val stripTracking = settingsManager.stripTrackingParams
        rssScope.launch {
            val items = RssFeedManager.fetchAllFeeds(sources, stripTracking)
            val json = RssFeedManager.itemsToJson(items)
            cachedRssItemsJson = json
            val activeSession = sessions.getOrNull(currentSessionIndex)
            if (activeSession == session || currentPageUrl.contains("startpage.html")) {
                pushRssDataToStartpage(activeSession ?: session, loading = false, itemsJson = json)
            }
        }
    }

    private fun handleStartpageAction(session: GeckoSession, actionUriStr: String) {
        try {
            val uri = Uri.parse(actionUriStr)
            when (uri.host) {
                "add-site" -> {
                    val country = uri.getQueryParameter("country") ?: "Other"
                    val name = uri.getQueryParameter("name") ?: ""
                    val url = uri.getQueryParameter("url") ?: ""
                    if (name.isNotBlank() && url.isNotBlank()) {
                        newsVaultManager.addCustomSite(country, name, url)
                        pushVaultDataToStartpage(session)
                    }
                }
                "remove-site" -> {
                    val id = uri.getQueryParameter("id") ?: ""
                    if (id.isNotBlank()) {
                        newsVaultManager.removeCustomSite(id)
                        pushVaultDataToStartpage(session)
                    }
                }
                "refresh-rss" -> {
                    refreshRssFeed(session, force = true)
                }
                "toggle-rss" -> {
                    val id = uri.getQueryParameter("id") ?: ""
                    val enabled = uri.getQueryParameter("enabled")?.toBoolean() ?: true
                    if (id.isNotBlank()) {
                        newsVaultManager.toggleRssSource(id, enabled)
                        cachedRssItemsJson = null
                        pushVaultDataToStartpage(session)
                    }
                }
                "add-rss" -> {
                    val name = uri.getQueryParameter("name") ?: ""
                    val url = uri.getQueryParameter("url") ?: ""
                    if (name.isNotBlank() && url.isNotBlank()) {
                        newsVaultManager.addCustomRssSource(name, url)
                        cachedRssItemsJson = null
                        pushVaultDataToStartpage(session)
                        refreshRssFeed(session, force = true)
                    }
                }
                "remove-rss" -> {
                    val id = uri.getQueryParameter("id") ?: ""
                    if (id.isNotBlank()) {
                        newsVaultManager.removeCustomRssSource(id)
                        cachedRssItemsJson = null
                        pushVaultDataToStartpage(session)
                    }
                }
                "open-article" -> {
                    val id = uri.getQueryParameter("id") ?: ""
                    if (id.isNotBlank()) {
                        isNavigatingToInternalActivity = true
                        val intent = Intent(this, OfflineArticleActivity::class.java).apply {
                            putExtra(OfflineArticleActivity.EXTRA_ARTICLE_ID, id)
                        }
                        startActivity(intent)
                    }
                }
                "delete-article" -> {
                    val id = uri.getQueryParameter("id") ?: ""
                    if (id.isNotBlank()) {
                        newsVaultManager.deleteArticle(id)
                        pushVaultDataToStartpage(session)
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun createNewTab(url: String = "resource://android/assets/startpage.html") {
        val runtime = geckoRuntime ?: return

        val sessionSettingsBuilder = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .useTrackingProtection(settingsManager.adBlockEnabled)

        if (settingsManager.isDesktopMode) {
            sessionSettingsBuilder
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                .userAgentOverride("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
        } else {
            val ua = settingsManager.customUserAgent
            if (ua.isNotEmpty()) {
                sessionSettingsBuilder.userAgentOverride(ua)
            }
        }

        val session = GeckoSession(sessionSettingsBuilder.build())
        session.settings.allowJavascript = !settingsManager.disableJs

        session.promptDelegate = object : PromptDelegate {
            override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptDelegate.PromptResponse> {
                return GeckoResult.fromValue(prompt.dismiss())
            }
        }

        session.navigationDelegate = object : NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                val safeUrl = url ?: ""
                sessionUrls[session] = safeUrl
                if (sessions.getOrNull(currentSessionIndex) == session) {
                    currentPageUrl = safeUrl
                    if (safeUrl.startsWith("resource://")) {
                        urlEditText.setText("")
                    } else {
                        urlEditText.setText(safeUrl)
                    }
                    updateSecurityLockUi(safeUrl, lastSecurityInfo)
                }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val reqUrl = request.uri

                if (reqUrl.startsWith("app-action://")) {
                    runOnUiThread { handleStartpageAction(session, reqUrl) }
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }

                if (request.target != NavigationDelegate.TARGET_WINDOW_NONE && settingsManager.stripTrackingParams) {
                    val cleaned = UrlPrivacyHelper.stripTrackingParams(reqUrl)
                    if (cleaned != reqUrl) {
                        runOnUiThread { session.loadUri(cleaned) }
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                }

                if (request.target != NavigationDelegate.TARGET_WINDOW_NONE &&
                    settingsManager.httpsOnly &&
                    UrlPrivacyHelper.isInsecureHttp(reqUrl)
                ) {
                    val host = UrlPrivacyHelper.extractHost(reqUrl) ?: reqUrl
                    if (host !in httpAllowedHostsThisSession) {
                        val result = GeckoResult<AllowOrDeny>()
                        runOnUiThread {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle(getString(R.string.https_warning_title))
                                .setMessage(getString(R.string.https_warning_message, host))
                                .setPositiveButton(getString(R.string.https_upgrade_btn)) { _, _ ->
                                    result.complete(AllowOrDeny.DENY)
                                    val upgraded = reqUrl.replaceFirst("http://", "https://", ignoreCase = true)
                                    session.loadUri(upgraded)
                                }
                                .setNeutralButton(getString(R.string.https_continue_http_btn)) { _, _ ->
                                    httpAllowedHostsThisSession.add(host)
                                    result.complete(AllowOrDeny.ALLOW)
                                }
                                .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                                    result.complete(AllowOrDeny.DENY)
                                }
                                .setCancelable(false)
                                .show()
                        }
                        return result
                    }
                }

                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
        }

        session.progressDelegate = object : ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (sessions.getOrNull(currentSessionIndex) != session) return
                if (progress in 1..99) {
                    isPageLoading = true
                    pageProgressBar.visibility = View.VISIBLE
                    pageProgressBar.progress = progress
                    btnReload.setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                } else {
                    isPageLoading = false
                    pageProgressBar.visibility = View.GONE
                    btnReload.setImageResource(android.R.drawable.ic_popup_sync)
                }
            }

            override fun onSecurityChange(session: GeckoSession, securityInfo: ProgressDelegate.SecurityInformation) {
                if (sessions.getOrNull(currentSessionIndex) == session) {
                    lastSecurityInfo = securityInfo
                    updateSecurityLockUi(currentPageUrl, securityInfo)
                }
            }

            override fun onPageStart(session: GeckoSession, url: String) {
                sessionUrls[session] = url
                if (sessions.getOrNull(currentSessionIndex) == session) {
                    currentPageUrl = url
                    isReaderModeActive = false
                    btnReader.setColorFilter(Color.parseColor("#CCCCCC"))
                    updateSecurityLockUi(url, null)
                }

                val host = UrlPrivacyHelper.extractHost(url)
                if (UrlPrivacyHelper.isRuDomain(url) &&
                    host != null &&
                    host !in UrlPrivacyHelper.TRUSTED_RU_HOSTS &&
                    host !in dismissedRuHostsThisSession &&
                    !isRuDialogShowing
                ) {
                    isRuDialogShowing = true
                    runOnUiThread {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle(getString(R.string.warning_title))
                            .setMessage(getString(R.string.warning_ru_domain))
                            .setPositiveButton(getString(R.string.warning_understand_risk)) { _, _ ->
                                isRuDialogShowing = false
                            }
                            .setNeutralButton(getString(R.string.warning_dont_ask_session)) { _, _ ->
                                dismissedRuHostsThisSession.add(host)
                                isRuDialogShowing = false
                            }
                            .setNegativeButton(getString(R.string.warning_leave_site)) { _, _ ->
                                isRuDialogShowing = false
                                session.stop()
                                loadUrl("resource://android/assets/startpage.html")
                            }
                            .setCancelable(false)
                            .show()
                    }
                }

                if (!url.startsWith("resource://")) {
                    if (settingsManager.stripReferrer) {
                        val stripRefJs = "javascript:(function(){" +
                            "try {" +
                            "  Object.defineProperty(document, 'referrer', { get: function() { return ''; }, configurable: true });" +
                            "} catch(e) {}" +
                            "})();"
                        session.loadUri(stripRefJs)
                    }

                    val customJs = settingsManager.userscript
                    if (customJs.isNotEmpty()) {
                        session.loadUri("javascript:(function(){$customJs})();")
                    }
                }

                if (sessions.getOrNull(currentSessionIndex) == session) {
                    if (url.startsWith("resource://")) {
                        urlEditText.setText("")
                        if (url.contains("startpage.html")) {
                            session.loadUri("javascript:if(window.setLanguage){setLanguage('${settingsManager.appLanguage}');}")
                        }
                    } else {
                        urlEditText.setText(url)
                    }
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (sessions.getOrNull(currentSessionIndex) == session) {
                    isPageLoading = false
                    pageProgressBar.visibility = View.GONE
                    btnReload.setImageResource(android.R.drawable.ic_popup_sync)
                }
                val sessionUrl = sessionUrls[session] ?: ""
                if (sessionUrl.contains("startpage.html")) {
                    session.loadUri("javascript:if(window.setLanguage){setLanguage('${settingsManager.appLanguage}');}")
                    pushVaultDataToStartpage(session)
                    refreshRssFeed(session, force = false)
                }
            }
        }

        session.open(runtime)

        sessions.add(session)
        currentSessionIndex = sessions.size - 1

        switchToSession(currentSessionIndex)
        loadUrl(url)
    }

    private fun switchToSession(index: Int) {
        if (index in sessions.indices) {
            currentSessionIndex = index
            val session = sessions[index]
            geckoView.setSession(session)
            currentPageUrl = sessionUrls[session] ?: ""
            isReaderModeActive = false
            btnReader.setColorFilter(Color.parseColor("#CCCCCC"))
            if (currentPageUrl.startsWith("resource://")) {
                urlEditText.setText("")
            } else {
                urlEditText.setText(currentPageUrl)
            }
            updateSecurityLockUi(currentPageUrl, null)
            findInPageBar.visibility = View.GONE
        }
    }

    private fun loadUrl(url: String) {
        sessions.getOrNull(currentSessionIndex)?.loadUri(url)
    }

    private fun destroyAllSessions() {
        sessions.forEach {
            try { it.close() } catch (_: Exception) {}
        }
        sessions.clear()
        sessionUrls.clear()
        currentSessionIndex = -1
        currentPageUrl = ""
        dismissedRuHostsThisSession.clear()
        httpAllowedHostsThisSession.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        rssScope.cancel()
        onArticleExtractedCallback = null
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        destroyAllSessions()
    }
}
