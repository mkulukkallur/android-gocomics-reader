package com.personal.gocomicsreader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DatePickerDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

/**
 * Two modes in one activity:
 *  - Browse: the real gocomics.com in a WebView (you sign in there yourself; the WebView keeps the
 *    site's cookies, the app never sees or stores your password). Clutter is hidden with CSS.
 *  - Reader: the current strip only, in a zoomable image view, with prev/next/date navigation.
 *    The strip page is loaded in an invisible WebView with your session, and the strip image URL is
 *    read from that page, exactly as the site would show it to you.
 */
class MainActivity : Activity() {

    companion object {
        const val BASE = "https://www.gocomics.com"
        /** Your favorites live at /profile/<name>/comics; the name is asked once and kept on the phone. */
        fun myComicsUrl(profile: String) = "$BASE/profile/${android.net.Uri.encode(profile)}/comics"
        val STRIP_RE = Regex("^https?://(?:www\\.)?gocomics\\.com/([a-z0-9-]+)/(\\d{4})/(\\d{2})/(\\d{2})")

        // Ad / tracking hosts: requests to these get an empty response (pages load faster, no popups).
        val BLOCKED_HOSTS = listOf(
            "doubleclick.net", "googlesyndication.com", "googletagservices.com", "adservice.google",
            "amazon-adsystem.com", "taboola.com", "outbrain.com", "criteo.", "pubmatic.com",
            "rubiconproject.com", "adnxs.com", "moatads.com", "scorecardresearch.com", "openx.net",
            "casalemedia.com", "teads.tv", "sharethrough.com", "33across.com", "indexww.com",
            "adsrvr.org", "quantserve.com", "lijit.com", "sovrn.com", "media.net", "gumgum.com",
            "adthrive.com", "cafemedia.com", "connatix.com", "primis.tech", "yieldmo.com", "triplelift.com", "smartadserver.com"
        )

        // Hides site clutter in Browse mode. Kept conservative so sign-in and navigation still work.
        const val CLEAN_CSS = """
            [aria-label="Advertisement"], [class*="advertisement" i], [class*="AdSlot"], [class*="adSlot"],
            [class*="advertisingUnit"], [class*="adthrive"], [id^="AdThrive"], [class*="vf-promo"],
            [class*="recirculation-ad"],
            [id^="google_ads"], [id^="div-gpt-ad"], iframe[src*="doubleclick"], iframe[id*="google_ads"],
            [class*="upsell" i], [class*="newsletter" i], footer,
            [id^="sp_message_container"], [class*="sp_veil"], [class*="tp-modal"], [class*="tp-backdrop"]
            { display: none !important; }
            html, body { overflow: auto !important; }
        """

        // Reads the strip from a GoComics comic page. Returns null fields until the page has rendered.
        const val EXTRACT_JS = """
            (function(){
              function q(s){ return document.querySelector(s); }
              var img = q('button[class*="lightboxTrigger"] img') || q('img[class*="comic__image"]');
              var og = q('meta[property="og:image"]');
              var canon = q('link[rel="canonical"]');
              var prev = q('a[class*="controls__button_previous"]');
              var next = q('a[class*="controls__button_next"]');
              var h1 = q('h1');
              // Strip date, e.g. alt="... for December 3, 2026" -> "2026/12/03" (landing pages have no date in the URL).
              var date = null, m = img && /for ([A-Z][a-z]+ \d{1,2}, \d{4})\s*$/.exec(img.alt || '');
              if (m) { var d = new Date(m[1]); if (!isNaN(d)) date = d.getFullYear() + '/' +
                  ('0' + (d.getMonth() + 1)).slice(-2) + '/' + ('0' + d.getDate()).slice(-2); }
              return JSON.stringify({
                date: date,
                img: img ? (img.currentSrc || img.src) : null,
                og: og ? og.content : null,
                url: canon ? canon.href : location.href,
                prev: prev && prev.getAttribute('href') ? prev.href : null,
                next: next && next.getAttribute('href') ? next.href : null,
                name: h1 ? h1.textContent.trim() : null,
                title: document.title
              });
            })()
        """

        /**
         * Defines window.gcrTarget(img): the dated strip URL for a strip image, also on feed pages
         * such as My Comics, where each strip sits in a "comicViewer" block with its comic's link.
         * Also makes a tap on a strip open it (in the reader, via shouldOverrideUrlLoading).
         */
        const val BROWSE_HELPERS_JS = """
            (function(){
              if (window.gcrTarget) return;
              window.gcrTarget = function(img){
                var m = /for ([A-Z][a-z]+ \d{1,2}, \d{4})\s*$/.exec(img.alt || ''); if (!m) return null;
                var d = new Date(m[1]); if (isNaN(d)) return null;
                var box = img.closest('[class*="comicViewer"]'), slug = null;
                if (box) { var links = box.querySelectorAll('a[href]');
                  for (var i = 0; i < links.length && !slug; i++) {
                    var h = links[i].getAttribute('href'); if (/^\/[a-z0-9-]+$/.test(h)) slug = h; } }
                if (!slug) { var p = /^\/([a-z0-9-]+)\/?$/.exec(location.pathname); if (p) slug = '/' + p[1]; }
                if (!slug) return null;
                return location.origin + slug + '/' + d.getFullYear() + '/' +
                  ('0' + (d.getMonth() + 1)).slice(-2) + '/' + ('0' + d.getDate()).slice(-2);
              };
              document.addEventListener('click', function(e){
                var b = e.target.closest && e.target.closest('[class*="lightboxTrigger"]');
                var img = b && b.querySelector('img[class*="comic__image"]');
                var t = img && window.gcrTarget(img);
                if (t) { e.preventDefault(); e.stopPropagation(); location.href = t; }
              }, true);
            })()
        """

        /** URL the "Read this comic" button opens: the first strip on the page, or "" if none. */
        const val COMIC_TARGET_JS = """
            (function(){
              var img = document.querySelector('img[class*="comic__image"]'); if (!img) return '';
              return (window.gcrTarget && window.gcrTarget(img)) || location.href;
            })()
        """
    }

    private lateinit var browser: WebView
    private lateinit var loader: WebView
    private lateinit var browseContainer: View
    private lateinit var readerContainer: View
    private lateinit var comicImage: ZoomImageView
    private lateinit var readerProgress: ProgressBar
    private lateinit var browseProgress: ProgressBar
    private lateinit var readerMessage: TextView
    private lateinit var readerTitle: TextView
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnDate: Button
    private lateinit var btnOpenReader: Button
    private lateinit var topBar: View
    private lateinit var bottomBar: View

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("reader", MODE_PRIVATE) }

    // Reader state
    private var inReader = false
    private var pageUrl: String? = null
    private var prevUrl: String? = null
    private var nextUrl: String? = null
    private var slug: String? = null
    private var comicName: String? = null
    private var stripDate: Calendar? = null
    private var loadToken = 0
    private var loaderCommitted = false
    private var pageRequested: String? = null
    private var barsVisible = true

    /** When true, a strip URL opened in Browse stays there (user tapped "Web" in the reader). */
    private var allowStripInBrowser = false
    private var wasOnSignIn = false
    private var readerTarget: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        browser = findViewById(R.id.browser)
        loader = findViewById(R.id.loader)
        browseContainer = findViewById(R.id.browseContainer)
        readerContainer = findViewById(R.id.readerContainer)
        comicImage = findViewById(R.id.comicImage)
        readerProgress = findViewById(R.id.readerProgress)
        browseProgress = findViewById(R.id.browseProgress)
        readerMessage = findViewById(R.id.readerMessage)
        readerTitle = findViewById(R.id.readerTitle)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnDate = findViewById(R.id.btnDate)
        btnOpenReader = findViewById(R.id.btnOpenReader)
        topBar = findViewById(R.id.readerTopBar)
        bottomBar = findViewById(R.id.readerBottomBar)

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(browser, true) // some sign-in flows use a separate auth domain
            setAcceptThirdPartyCookies(loader, false)
        }
        setupWebView(browser)
        setupWebView(loader)
        browser.settings.apply {
            builtInZoomControls = true
            displayZoomControls = false
        }
        browser.webViewClient = BrowseClient()
        loader.webViewClient = LoaderClient()

        findViewById<Button>(R.id.btnMyComics).apply {
            setOnClickListener { openMyComics() }
            setOnLongClickListener { askProfileName(); true } // long-press to change the profile name
        }
        findViewById<Button>(R.id.btnAtoZ).setOnClickListener { browse("$BASE/comics/a-to-z") }
        findViewById<Button>(R.id.btnSignIn).setOnClickListener { browse("$BASE/sign-in") }
        findViewById<Button>(R.id.btnAccount).setOnClickListener { browse("$BASE/account") }
        findViewById<Button>(R.id.btnResume).setOnClickListener {
            val last = prefs.getString("lastUrl", null)
            if (last != null) openReader(last)
            else Toast.makeText(this, "Open a comic first", Toast.LENGTH_SHORT).show()
        }
        btnOpenReader.setOnClickListener { (readerTarget ?: browser.url)?.let { openReader(it) } }

        findViewById<Button>(R.id.btnBack).setOnClickListener { showBrowse() }
        findViewById<Button>(R.id.btnWeb).setOnClickListener {
            val url = pageUrl ?: return@setOnClickListener
            allowStripInBrowser = true
            showBrowse()
            browser.loadUrl(url)
        }
        btnPrev.setOnClickListener { prevUrl?.let { loadStrip(it) } }
        btnNext.setOnClickListener { nextUrl?.let { loadStrip(it) } }
        btnDate.setOnClickListener { pickDate() }
        comicImage.onSwipe = { dir ->
            val target = if (dir > 0) nextUrl else prevUrl
            if (target != null) loadStrip(target)
            else Toast.makeText(this, if (dir > 0) "No newer strip" else "No older strip", Toast.LENGTH_SHORT).show()
        }
        comicImage.onTap = { toggleBars() }

        if (savedInstanceState != null) browser.restoreState(savedInstanceState)
        else browser.loadUrl(prefs.getString("profile", null)?.let { myComicsUrl(it) } ?: "$BASE/sign-in")
        main.post(comicDetector)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // Drop the WebView marker so the site serves its normal mobile page (and sign-in providers don't refuse).
            userAgentString = userAgentString.replace("; wv", "")
        }
    }

    private fun isBlocked(req: WebResourceRequest): Boolean {
        val host = req.url.host ?: return false
        return BLOCKED_HOSTS.any { host.contains(it) }
    }

    private fun emptyResponse() =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    // ---------------- Browse mode ----------------

    private fun browse(url: String) {
        allowStripInBrowser = false
        showBrowse()
        browser.loadUrl(url)
    }

    private fun openMyComics() {
        val profile = prefs.getString("profile", null)
        if (profile == null) askProfileName() else browse(myComicsUrl(profile))
    }

    private fun askProfileName() {
        val input = android.widget.EditText(this).apply {
            hint = "e.g. the name in gocomics.com/profile/NAME"
            setText(prefs.getString("profile", ""))
            setSingleLine()
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Your GoComics profile name")
            .setMessage("My Comics opens gocomics.com/profile/<name>/comics. Long-press My Comics to change it later.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().trim('/')
                if (name.isNotEmpty()) {
                    prefs.edit().putString("profile", name).apply()
                    browse(myComicsUrl(name))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBrowse() {
        inReader = false
        loadToken++ // cancel any pending reader load
        loader.stopLoading()
        readerContainer.visibility = View.GONE
        browseContainer.visibility = View.VISIBLE
    }

    private fun injectCss(w: WebView) {
        val css = CLEAN_CSS.replace("\n", " ").replace("\\", "\\\\").replace("'", "\\'")
        w.evaluateJavascript(
            "(function(){var s=document.getElementById('gcr-clean');" +
                "if(!s){s=document.createElement('style');s.id='gcr-clean';(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent='$css';})()", null
        )
        if (w === browser) w.evaluateJavascript(BROWSE_HELPERS_JS, null)
    }

    /** Shows the "Read this comic" button while the browser page contains a strip. */
    private val comicDetector = object : Runnable {
        override fun run() {
            if (!inReader && !isFinishing) {
                browser.evaluateJavascript(COMIC_TARGET_JS) { v ->
                    val target = try { org.json.JSONTokener(v ?: "null").nextValue() as? String } catch (e: Exception) { null }
                    readerTarget = target?.takeIf { it.startsWith("http") }
                    btnOpenReader.visibility = if (readerTarget != null) View.VISIBLE else View.GONE
                }
            }
            main.postDelayed(this, 1500)
        }
    }

    private inner class BrowseClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (request.isForMainFrame && !allowStripInBrowser && STRIP_RE.containsMatchIn(url)) {
                openReader(url); return true
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (isBlocked(request)) emptyResponse() else null

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            browseProgress.visibility = View.VISIBLE
            btnOpenReader.visibility = View.GONE
            injectCss(view)
        }

        override fun onPageFinished(view: WebView, url: String) {
            browseProgress.visibility = View.GONE
            injectCss(view)
            CookieManager.getInstance().flush()
        }

        // Fires for in-page (single-page-app) navigation too, which shouldOverrideUrlLoading misses.
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            injectCss(view)
            // Just finished signing in (left the sign-in page for another GoComics page): go to My Comics.
            val onSignIn = url.contains("/sign-in") || url.contains("/sign-up")
            if (wasOnSignIn && !onSignIn && url.startsWith(BASE)) {
                wasOnSignIn = false
                main.post { openMyComics() }
                return
            }
            // Pages on an outside sign-in provider don't reset the flag.
            if (onSignIn || url.startsWith(BASE)) wasOnSignIn = onSignIn
            if (!inReader && !allowStripInBrowser && STRIP_RE.containsMatchIn(url)) {
                if (view.canGoBack()) view.goBack()
                openReader(url)
            }
        }
    }

    // ---------------- Reader mode ----------------

    private fun openReader(url: String) {
        inReader = true
        browseContainer.visibility = View.GONE
        readerContainer.visibility = View.VISIBLE
        setBars(true)
        loadStrip(url)
    }

    private fun loadStrip(url: String) {
        val token = ++loadToken
        pageUrl = url
        prevUrl = null; nextUrl = null
        updateNavButtons()
        readerMessage.visibility = View.GONE
        readerProgress.visibility = View.VISIBLE
        STRIP_RE.find(url)?.let { applyUrlInfo(url) }
        loader.stopLoading()
        loaderCommitted = false
        pageRequested = url
        loader.loadUrl(url)
        pollForStrip(token, url, System.currentTimeMillis())
    }

    private fun pollForStrip(token: Int, requested: String, started: Long) {
        if (token != loadToken) return
        loader.evaluateJavascript(EXTRACT_JS) { raw ->
            if (token != loadToken) return@evaluateJavascript
            val info = parseJsResult(raw)
            val img = info?.optString("img")?.takeIf { it.isNotBlank() && it != "null" }
            // Only read the page once the new document has replaced the previous strip's page.
            // For dated strips, also check the page's own URL matches the date we asked for.
            val wantDate = STRIP_RE.find(requested)?.value
            val gotUrl = info?.optString("url") ?: ""
            val rightDate = wantDate == null || STRIP_RE.find(gotUrl)?.value?.replace("://gocomics", "://www.gocomics") ==
                wantDate.replace("://gocomics", "://www.gocomics")
            if (info != null && img != null && loaderCommitted && rightDate) {
                onStripFound(token, info, img)
            } else if (System.currentTimeMillis() - started > 25_000) {
                showReaderError(
                    "Couldn't find the strip on this page.\n\nIf you're not signed in, or this date needs a " +
                        "subscription, tap \"Web\" to see the page, or go back and use Sign in."
                )
            } else {
                main.postDelayed({ pollForStrip(token, requested, started) }, 400)
            }
        }
    }

    private fun parseJsResult(raw: String?): JSONObject? = try {
        // evaluateJavascript returns the JSON string itself JSON-encoded.
        val s = org.json.JSONTokener(raw ?: "null").nextValue() as? String
        s?.let { JSONObject(it) }
    } catch (e: Exception) { null }

    private fun onStripFound(token: Int, info: JSONObject, img: String) {
        var canonical = info.optString("url").takeIf { it.isNotBlank() && it != "null" } ?: pageUrl!!
        val date = info.optString("date").takeIf { Regex("\\d{4}/\\d{2}/\\d{2}").matches(it) }
        if (!STRIP_RE.containsMatchIn(canonical) && date != null) {
            Regex("^https?://(?:www\\.)?gocomics\\.com/([a-z0-9-]+)/?$").find(canonical)?.let {
                canonical = "$BASE/${it.groupValues[1]}/$date"
            }
        }
        pageUrl = canonical
        prevUrl = info.optString("prev").takeIf { it.startsWith("http") }
        nextUrl = info.optString("next").takeIf { it.startsWith("http") }
        applyUrlInfo(canonical)
        info.optString("name").takeIf { it.isNotBlank() && it != "null" }?.let { name ->
            comicName = name
            readerTitle.text = name + (stripDate?.let { "\n" + formatLong(it) } ?: "")
        }
        updateNavButtons()
        if (STRIP_RE.containsMatchIn(canonical)) prefs.edit().putString("lastUrl", canonical).apply()
        val referer = loader.url ?: canonical
        val ua = loader.settings.userAgentString
        // The page picks a small srcset size for the off-screen WebView; ask the site's image
        // optimizer for a sharper copy so zooming stays crisp.
        val sharp = if (Regex("[?&]width=\\d+").containsMatchIn(img)) img.replace(Regex("width=\\d+"), "width=2000") else img
        Thread {
            val bmp = try { downloadBitmap(sharp, referer, ua) ?: downloadBitmap(img, referer, ua) } catch (e: Exception) { null }
            main.post {
                if (token != loadToken) return@post
                readerProgress.visibility = View.GONE
                if (bmp != null) {
                    comicImage.setComic(bmp)
                } else {
                    showReaderError("The strip image didn't load. Check your connection and try again.")
                }
            }
        }.start()
    }

    private fun downloadBitmap(url: String, referer: String, ua: String): Bitmap? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Referer", referer)
            CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
        }
        try {
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            // Keep the bitmap below the GPU texture limit (~4096 px) so it can be drawn.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            conn.disconnect()
        }
    }

    private fun applyUrlInfo(url: String) {
        val m = STRIP_RE.find(url)
        if (m != null) {
            if (slug != m.groupValues[1]) comicName = null
            slug = m.groupValues[1]
            stripDate = Calendar.getInstance().apply {
                clear()
                set(m.groupValues[2].toInt(), m.groupValues[3].toInt() - 1, m.groupValues[4].toInt())
            }
            btnDate.text = formatShort(stripDate!!)
            val name = comicName ?: slug!!.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.US) }
            readerTitle.text = name + "\n" + formatLong(stripDate!!)
        } else {
            // Comic landing page (latest strip): slug is the first path segment.
            slug = Regex("^https?://(?:www\\.)?gocomics\\.com/([a-z0-9-]+)").find(url)?.groupValues?.get(1)
            btnDate.text = "Date"
        }
    }

    private fun updateNavButtons() {
        btnPrev.isEnabled = prevUrl != null; btnPrev.alpha = if (prevUrl != null) 1f else 0.35f
        btnNext.isEnabled = nextUrl != null; btnNext.alpha = if (nextUrl != null) 1f else 0.35f
    }

    private fun showReaderError(msg: String) {
        readerProgress.visibility = View.GONE
        comicImage.setComic(null)
        readerMessage.text = msg
        readerMessage.visibility = View.VISIBLE
        setBars(true)
    }

    private fun pickDate() {
        val s = slug ?: return
        val c = stripDate ?: Calendar.getInstance()
        DatePickerDialog(this, { _, y, mo, d ->
            loadStrip(String.format(Locale.US, "%s/%s/%04d/%02d/%02d", BASE, s, y, mo + 1, d))
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    private fun toggleBars() = setBars(!barsVisible)

    private fun setBars(visible: Boolean) {
        barsVisible = visible
        val v = if (visible) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
    }

    private fun formatShort(c: Calendar) =
        String.format(Locale.US, "%1\$ta %1\$tb %1\$te, %1\$tY", c)

    private fun formatLong(c: Calendar) =
        String.format(Locale.US, "%1\$tA, %1\$tB %1\$te, %1\$tY", c)

    private inner class LoaderClient : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (isBlocked(request)) emptyResponse() else null

        override fun onPageCommitVisible(view: WebView, url: String) {
            loaderCommitted = true
        }

        override fun onPageFinished(view: WebView, url: String) {
            // Ignore a late "finished" from the page we just navigated away from.
            if (url.trimEnd('/') == pageRequested?.trimEnd('/')) loaderCommitted = true
        }
    }

    // ---------------- Lifecycle ----------------

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            inReader -> showBrowse()
            browser.canGoBack() -> browser.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        browser.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        loader.destroy()
        browser.destroy()
        super.onDestroy()
    }
}
