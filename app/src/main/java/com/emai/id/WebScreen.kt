package com.emai.id

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.os.Message
import android.webkit.WebSettings
import android.webkit.JavascriptInterface
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Halaman Web per akun (permintaan Bos 2026-12-29, kayak YouAi):
 * tiap akun EmAil punya profil WebView sendiri, cookie/sesi web
 * terpisah per akun. Pindah akun = WebView baru dengan profil akun
 * itu, sesi ngikut, tidak tembus ke akun lain.
 *
 * Pemisahan memakai androidx.webkit multi-profile (cara yang sama
 * dengan YouAi). Kalau WebView di HP tidak mendukung multi-profile,
 * cookie jadi global — itu ditampilkan apa adanya di layar, bukan
 * diklaim terpisah.
 */
// Warna header disamakan ke panel daftar akun email (ungu gelap
// Panel/Cell/Txt/Muted EmAil, ikut dynamic), bukan panel ke header
// (Bos 2026-12-31: "warna header samain ajh biar enak di lihatnya",
// "kebalik coy"). Bentuk header tetap kayak YouAi.
private val WebHeaderBg: Color get() = Panel
private val WebHeaderSurface: Color get() = Cell
private val WebHeaderBorder: Color get() = Muted.copy(alpha = 0.35f)
private val WebHeaderText: Color get() = Txt
private val WebHeaderMuted: Color get() = Muted
private val WebHeaderMenu: Color get() = Panel

@Composable
private fun WebAccountAvatar(name: String, size: androidx.compose.ui.unit.Dp) {
    val palette = listOf(
        Color(0xFF3E7C74), Color(0xFFB8862B), Color(0xFF5B6ABF),
        Color(0xFF8A4B7A), Color(0xFF4B7A3E))
    val bg = palette[(name.hashCode() and Int.MAX_VALUE) % palette.size]
    val initials = name.filter { it.isLetterOrDigit() }.take(2).uppercase()
        .ifEmpty { "?" }
    Box(Modifier.size(size).clip(CircleShape).background(bg),
        contentAlignment = Alignment.Center) {
        Text(initials, color = Color.White,
            fontSize = if (size >= 32.dp) 12.sp else 10.sp,
            fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

private fun webPrefs(ctx: Context) =
    ctx.getSharedPreferences("emai_web", Context.MODE_PRIVATE)

private fun lastUrl(ctx: Context, accId: String): String {
    val saved = webPrefs(ctx).getString("url|$accId", null)?.trim()
    // Alamat tersimpan kosong/about:blank/bukan http = mulai dari Google,
    // jangan buka halaman Web dalam keadaan blank (laporan Bos 2026-12-30).
    return if (saved.isNullOrBlank() || saved == "about:blank" ||
        !(saved.startsWith("http://") || saved.startsWith("https://")))
        "https://www.google.com" else saved
}

private fun saveUrl(ctx: Context, accId: String, url: String) {
    if (url.startsWith("http")) webPrefs(ctx).edit()
        .putString("url|$accId", url).apply()
}

// Bookmark WebView (Bos 2026-12-31, biar nggak bolak-balik
// copy-paste): judul+URL teks saja biar nggak bengkak. Satu daftar
// buat semua akun, ketuk = buka di WebView akun aktif, sesi tetap.
// Riwayat dihapus Bos 2026-12-31: browser di email cuma sebentar
// buat keperluan, riwayat nggak penting.
private data class WebLink(val title: String, val url: String)

private fun loadLinks(ctx: Context, key: String): List<WebLink> =
    webPrefs(ctx).getString(key, null)?.lines()
        ?.mapNotNull { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2 && parts[1].startsWith("http"))
                WebLink(parts[0], parts[1]) else null
        } ?: emptyList()

private fun saveLinks(ctx: Context, key: String, links: List<WebLink>) {
    webPrefs(ctx).edit().putString(key, links.joinToString("\n") {
        it.title.replace("\t", " ").replace("\n", " ") + "\t" + it.url
    }).apply()
}

private fun addBookmark(ctx: Context, title: String?, url: String) {
    if (!url.startsWith("http")) return
    val rest = loadLinks(ctx, "bookmarks").filter { it.url != url }
    val entry = WebLink(title?.takeIf { it.isNotBlank() } ?: url, url)
    saveLinks(ctx, "bookmarks", listOf(entry) + rest)
}

// Hapus bookmark: tekan lama judulnya di panel (Bos 2026-12-31,
// bookmark tesnya mau dihapus).
private fun removeBookmark(ctx: Context, url: String) {
    saveLinks(ctx, "bookmarks",
        loadLinks(ctx, "bookmarks").filter { it.url != url })
}

// Edit bookmark judul/URL (Bos 2026-12-31: "sekalian tambah opsi
// edit suatu saat pasti kepake lagi"): tekan lama judul di panel
// keluar dialog Edit + Hapus, urutan daftar tetap.
private fun updateBookmark(ctx: Context, oldUrl: String,
                           title: String, url: String) {
    if (!url.startsWith("http")) return
    val entry = WebLink(title.takeIf { it.isNotBlank() } ?: url, url)
    saveLinks(ctx, "bookmarks", loadLinks(ctx, "bookmarks")
        .map { if (it.url == oldUrl) entry else it }
        .distinctBy { it.url })
}


// Password otomatis WebView (Bos 2026-12-31): password login situs
// disimpan per akun email + per host, TERENKRIPSI AES-GCM dengan
// kunci di Android Keystore (tidak pernah plain text di prefs).
// Isi otomatis cuma kalau host persis sama + https, situs beda
// origin tidak pernah diisi.
private data class SavedPw(val accId: String, val host: String,
                           val username: String, val password: String)

private fun pwPrefs(ctx: Context) =
    ctx.getSharedPreferences("emai_web_pw", Context.MODE_PRIVATE)

private fun pwKey(): javax.crypto.SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getEntry("emai_web_pw", null) as? KeyStore.SecretKeyEntry)
        ?.let { return it.secretKey }
    val gen = KeyGenerator.getInstance(
        android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
        "AndroidKeyStore")
    gen.init(android.security.keystore.KeyGenParameterSpec.Builder(
        "emai_web_pw",
        android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
            android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(
            android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build())
    return gen.generateKey()
}

private fun loadPasswords(ctx: Context): List<SavedPw> = runCatching {
    val raw = pwPrefs(ctx).getString("vault", null) ?: return emptyList()
    val parts = raw.split(":", limit = 2)
    if (parts.size != 2) return emptyList()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, pwKey(),
        GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
    val json = String(cipher.doFinal(
        Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    val arr = JSONArray(json)
    (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        SavedPw(o.getString("a"), o.getString("h"),
            o.getString("u"), o.getString("p"))
    }
}.getOrDefault(emptyList())

private fun savePasswords(ctx: Context, list: List<SavedPw>) {
    runCatching {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject()
            .put("a", it.accId).put("h", it.host)
            .put("u", it.username).put("p", it.password)) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, pwKey())
        val packed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
            ":" + Base64.encodeToString(
                cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP)
        pwPrefs(ctx).edit().putString("vault", packed).apply()
    }
}

private fun upsertPassword(ctx: Context, pw: SavedPw) {
    savePasswords(ctx, listOf(pw) + loadPasswords(ctx).filterNot {
        it.accId == pw.accId && it.host == pw.host &&
            it.username == pw.username })
}

private fun deletePassword(ctx: Context, pw: SavedPw) {
    savePasswords(ctx, loadPasswords(ctx).filterNot {
        it.accId == pw.accId && it.host == pw.host &&
            it.username == pw.username })
}

private fun hostOf(url: String?): String? =
    url?.let { runCatching { Uri.parse(it) }.getOrNull() }
        ?.takeIf { it.scheme == "https" }?.host?.lowercase()

// Script isi + tangkap login. Isi: kolom username/email + password
// yang kelihatan, cuma host yang sudah dicek di Kotlin. Tangkap:
// submit form / klik tombol di form berisi password -> bridge
// minta izin simpan ke Bos (tidak simpan diam-diam).
private fun passwordScript(username: String?, password: String?): String {
    val u = JSONObject.quote(username ?: "")
    val pw = JSONObject.quote(password ?: "")
    return """
(function(){
 if(window.__emaiPw) { window.__emaiPwFill && window.__emaiPwFill(); return; }
 window.__emaiPw = true;
 var U = $u, P = $pw;
 function visible(el){ return el && el.offsetParent !== null &&
   el.type !== 'hidden'; }
 function pwField(){ var l=document.querySelectorAll(
   'input[type=password]'); for(var i=0;i<l.length;i++)
   if(visible(l[i])) return l[i]; return null; }
 function userField(p){
   var sels=['input[type=email]','input[autocomplete=username]',
     'input[autocomplete=email]','input[name*=user i]',
     'input[name*=email i]','input[name*=login i]',
     'input[id*=user i]','input[id*=email i]'];
   for(var i=0;i<sels.length;i++){ var l=document.querySelectorAll(sels[i]);
     for(var j=0;j<l.length;j++) if(visible(l[j])) return l[j]; }
   if(p && p.form){ var l=p.form.querySelectorAll(
     'input[type=text],input:not([type])');
     for(var k=0;k<l.length;k++) if(visible(l[k])) return l[k]; }
   var t=document.querySelectorAll('input[type=text]');
   for(var m=0;m<t.length;m++) if(visible(t[m])) return t[m];
   return null; }
 function setVal(el,v){ if(!el||!v) return;
   var d=Object.getOwnPropertyDescriptor(
     window.HTMLInputElement.prototype,'value');
   if(d&&d.set) d.set.call(el,v); else el.value=v;
   el.dispatchEvent(new Event('input',{bubbles:true}));
   el.dispatchEvent(new Event('change',{bubbles:true})); }
 window.__emaiPwFill = function(){
   if(!U && !P) return;
   var p=pwField(), u=userField(p);
   if(u && !u.value) setVal(u,U);
   if(p && P && !p.value) setVal(p,P);
 };
 function capture(){
   var p=pwField(); if(!p||!p.value) return;
   var u=userField(p);
   try{ EmaiPw.onSubmit(location.host, u?u.value:'', p.value); }catch(e){}
 }
 document.addEventListener('submit',function(e){
   if(e.target && e.target.querySelector &&
      e.target.querySelector('input[type=password]')) capture();
 },true);
 document.addEventListener('click',function(e){
   var t=e.target;
   if(t && (t.type==='submit' ||
      (t.closest && t.closest('button,input[type=submit]')))){
     var p=pwField(); if(p) setTimeout(capture,50);
   }
 },true);
 window.__emaiPwFill();
 var n=0, iv=setInterval(function(){ window.__emaiPwFill();
   if(++n>10) clearInterval(iv); },700);
 try{ new MutationObserver(function(){ window.__emaiPwFill(); })
   .observe(document.documentElement,{childList:true,subtree:true});
 }catch(e){}
})();
""".trimIndent()
}

private fun normalizeUrl(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return "https://www.google.com"
    return if (t.startsWith("http://") || t.startsWith("https://")) t
    else if (t.contains(".") && !t.contains(" ")) "https://$t"
    else "https://www.google.com/search?q=" +
        java.net.URLEncoder.encode(t, "UTF-8")
}


/**
 * Cache WebView per akun, persis cara YouAi (MuseWebViewManager):
 * WebView akun dibuat SEKALI lalu disimpan dan dipakai lagi tiap
 * akun itu dibuka — tidak dibuat baru dan tidak di-destroy saat
 * pindah akun/tutup halaman. EmAil v0.1.67-0.1.69 bikin WebView
 * baru + destroy yang lama tiap pindah akun, hasilnya blank hitam
 * di HP Bos (laporan 2026-12-30); YouAi dengan cara cache ini jalan.
 */
private object EmaiWebViews {
    private val cache = LinkedHashMap<String, WebView>()
    private val progressCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val pageCallbacks =
        mutableMapOf<String, (String, String?, WebView) -> Unit>()
    private val savePwCallbacks =
        mutableMapOf<String, (SavedPw) -> Unit>()
    private val rendererCallbacks = mutableMapOf<String, () -> Unit>()
    private val lastProgress = mutableMapOf<String, Int>()

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreate(
        ctx: Context,
        acc: Account,
        multiProfile: Boolean,
        onProgress: (Int) -> Unit,
        onPageFinished: (String, String?, WebView) -> Unit,
        onRendererGone: () -> Unit,
        onSavePassword: (SavedPw) -> Unit,
    ): WebView {
        progressCallbacks[acc.id] = onProgress
        pageCallbacks[acc.id] = onPageFinished
        rendererCallbacks[acc.id] = onRendererGone
        savePwCallbacks[acc.id] = onSavePassword

        cache[acc.id]?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.post {
                existing.resumeTimers()
                existing.onResume()
                existing.requestLayout()
                existing.invalidate()
                if (existing.url.isNullOrBlank() ||
                    existing.url == "about:blank")
                    existing.loadUrl(lastUrl(ctx, acc.id))
            }
            return existing
        }

        // Profil dibuat SEBELUM WebView-nya, kayak YouAi.
        if (multiProfile) {
            ProfileStore.getInstance().getOrCreateProfile(acc.id)
        }

        val webView = WebView(ctx).apply {
            // Profil dipasang pertama, sebelum settings/navigasi.
            if (multiProfile) {
                val profile = ProfileStore.getInstance()
                    .getOrCreateProfile(acc.id)
                WebViewCompat.setProfile(this, acc.id)
                profile.cookieManager.setAcceptCookie(true)
                profile.cookieManager
                    .setAcceptThirdPartyCookies(this, true)
            } else {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance()
                    .setAcceptThirdPartyCookies(this, true)
            }
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(0xFF060A07.toInt())
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        (v as? WebView)?.let { nudgePaint(it) }
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        (v as? WebView)?.onPause()
                    }
                })
            settings.apply {
                // Buang penanda "; wv" biar login Google di WebView
                // tidak langsung ditolak.
                userAgentString = userAgentString.replace("; wv", "")
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                safeBrowsingEnabled = false
                setGeolocationEnabled(false)
                offscreenPreRaster = false
                // Login/daftar situs lain sering buka popup
                // (window.open / target=_blank, mis. Google):
                // tanpa ini popup-nya blank (laporan Bos
                // 2026-12-30 18:30). Popup dimuat di WebView
                // yang sama lewat onCreateWindow di bawah,
                // sesi profil akun ini tetap kepakai.
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
            // Bridge tangkap login: situs cuma bisa MINTA simpan,
            // tidak bisa membaca password tersimpan. Host dicek
            // ulang lawan URL WebView saat ini, beda = ditolak.
            addJavascriptInterface(object {
                @JavascriptInterface
                fun onSubmit(host: String, username: String,
                             password: String) {
                    val cur = hostOf(url) ?: return
                    if (cur != host.lowercase() || password.isEmpty())
                        return
                    val user = username.ifBlank { acc.email }
                    val pw = SavedPw(acc.id, cur, user, password)
                    val existing = loadPasswords(ctx).firstOrNull {
                        it.accId == pw.accId && it.host == pw.host &&
                            it.username == pw.username }
                    if (existing?.password == password) return
                    post { savePwCallbacks[acc.id]?.invoke(pw) }
                }
            }, "EmaiPw")
            webViewClient = object : WebViewClient() {
                // Persis YouAi: http/https dimuat di WebView,
                // skema lain (intent://, tel:, market:, app
                // login) dilempar ke app luar. Tanpa ini
                // redirect login/daftar situs lain jadi halaman
                // error blank ERR_UNKNOWN_URL_SCHEME.
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "https" || scheme == "http") {
                        return false
                    }
                    runCatching {
                        view?.context?.startActivity(
                            Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    pageCallbacks[acc.id]?.invoke(url, view.title, view)
                }
                override fun onRenderProcessGone(
                    view: WebView, detail: RenderProcessGoneDetail
                ): Boolean {
                    destroy(acc.id)
                    rendererCallbacks[acc.id]?.invoke()
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                // Popup login/daftar (window.open/target=_blank):
                // WebView anak sementara profil akun yang sama
                // menangkap URL popup, lalu URL-nya dimuat di
                // WebView utama dan anaknya dibuang. JANGAN
                // transport.webView = view (WebView utama jadi
                // host popup-nya sendiri) — crash FATAL
                // "Parent WebView cannot host its own popup
                // window" di HP Bos 2026-12-31 03:03.
                override fun onCreateWindow(
                    view: WebView, isDialog: Boolean,
                    isUserGesture: Boolean, resultMsg: Message
                ): Boolean {
                    val child = WebView(view.context)
                    if (multiProfile) {
                        WebViewCompat.setProfile(child, acc.id)
                    }
                    child.settings.javaScriptEnabled = true
                    child.settings.domStorageEnabled = true
                    var handled = false
                    fun capture(url: String?): Boolean {
                        if (handled || url.isNullOrBlank() ||
                            url == "about:blank") return handled
                        handled = true
                        val uri = Uri.parse(url)
                        val scheme = uri.scheme?.lowercase()
                        if (scheme == "https" || scheme == "http") {
                            view.loadUrl(url)
                        } else {
                            runCatching {
                                view.context.startActivity(
                                    Intent(Intent.ACTION_VIEW, uri))
                            }
                        }
                        child.post {
                            child.stopLoading()
                            child.destroy()
                        }
                        return true
                    }
                    child.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView?, request: WebResourceRequest?
                        ): Boolean = capture(request?.url?.toString())
                        override fun onPageStarted(
                            v: WebView?, url: String?,
                            favicon: Bitmap?
                        ) {
                            capture(url)
                        }
                    }
                    val transport = resultMsg.obj as
                        WebView.WebViewTransport
                    transport.webView = child
                    resultMsg.sendToTarget()
                    return true
                }
                override fun onCloseWindow(window: WebView) {
                    if (window.canGoBack()) window.goBack()
                }
                override fun onProgressChanged(
                    view: WebView, newProgress: Int
                ) {
                    // Throttle kayak YouAi: callback tiap 1% bikin
                    // recompose terus.
                    val last = lastProgress[acc.id] ?: -1
                    if (newProgress == 0 || newProgress == 100 ||
                        kotlin.math.abs(newProgress - last) >= 5) {
                        lastProgress[acc.id] = newProgress
                        progressCallbacks[acc.id]?.invoke(newProgress)
                    }
                }
            }
        }
        cache[acc.id] = webView
        return webView
    }

    private fun nudgePaint(webView: WebView) {
        webView.resumeTimers()
        webView.onResume()
        webView.post {
            webView.requestLayout()
            webView.invalidate()
            webView.evaluateJavascript(
                "(function(){try{requestAnimationFrame(function(){" +
                    "if(document.documentElement){" +
                    "document.documentElement.style.opacity='0.999';" +
                    "requestAnimationFrame(function(){" +
                    "document.documentElement.style.opacity='';});}})})()",
                null)
        }
    }

    fun destroy(id: String) {
        progressCallbacks.remove(id)
        pageCallbacks.remove(id)
        rendererCallbacks.remove(id)
        savePwCallbacks.remove(id)
        val webView = cache.remove(id) ?: return
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
    }
}

// Panel bookmark tersimpan (Bos 2026-12-31): muncul kanan atas
// kayak screenshot Bos, isinya langsung judul halaman saja — teks
// "Bookmark" dan alamat di panel dihapus. Ketuk judul langsung ke
// tujuan, klik di luar nutup sendiri. Tekan lama judul = hapus
// bookmark itu (Bos 2026-12-31).
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BoxScope.WebLinkPanel(
    links: List<WebLink>,
    emptyText: String,
    onPick: (WebLink) -> Unit,
    onLongPick: (WebLink) -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null
        ) { onClose() }
    )
    Box(
        Modifier.align(Alignment.TopEnd)
            .padding(end = 10.dp, top = 64.dp)
            .width(280.dp)
            .clip(FieldShape).background(Panel).padding(12.dp)
    ) {
        Column(Modifier.heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())) {
            if (links.isEmpty())
                Text(emptyText, color = Muted, fontSize = 12.sp)
            links.forEach { link ->
                Text(link.title, color = Txt, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { onPick(link) },
                            onLongClick = { onLongPick(link) })
                        .padding(vertical = 6.dp))
            }
        }
    }
}

@Composable
fun WebScreen(
    accounts: List<Account>,
    active: Account?,
    accent: Color,
    onPickAccount: (Account) -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val multiProfile = remember {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }
    var address by remember(active?.id) {
        mutableStateOf(active?.let { lastUrl(ctx, it.id) } ?: "")
    }
    var progress by remember(active?.id) { mutableStateOf(0) }
    var webView by remember(active?.id) { mutableStateOf<WebView?>(null) }
    // Naik kalau renderer WebView mati (layar hitam blank) supaya
    // AndroidView dibuat ulang dan load lagi, kayak renderEpoch YouAi.
    var epoch by remember(active?.id) { mutableStateOf(0) }

    BackHandler {
        val w = webView
        if (w != null && w.canGoBack()) w.goBack() else onBack()
    }

    var switcherMenuExpanded by remember(active?.id) { mutableStateOf(false) }
    var overflowMenuExpanded by remember(active?.id) { mutableStateOf(false) }
    var showAddress by remember(active?.id) { mutableStateOf(false) }
    val addressFocus = remember { FocusRequester() }
    var showBookmarks by remember(active?.id) { mutableStateOf(false) }
    // Naik tiap bookmark dihapus/diedit biar panel langsung ke-refresh.
    var bookmarkEpoch by remember { mutableStateOf(0) }
    // Bookmark yang lagi diedit (tekan lama judul di panel).
    var editing by remember { mutableStateOf<WebLink?>(null) }
    // Password otomatis: tawaran simpan sesudah submit login +
    // daftar password tersimpan akun aktif (menu titik tiga).
    var pendingSave by remember { mutableStateOf<SavedPw?>(null) }
    var showPasswords by remember(active?.id) { mutableStateOf(false) }
    var pwEpoch by remember { mutableStateOf(0) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        // Header persis YouAi: home bulat | pill akun
        // (avatar, nama, chevron) | cari, refresh, menu titik-tiga.
        // Ketuk pill akun membuka daftar akun 2 kolom kayak daftar
        // akun email (Bos 2026-12-31), bukan dropdown manjang.
        Row(
            Modifier.fillMaxWidth().background(WebHeaderBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Home ikut hilang pas kolom pencarian muncul, biar
            // kolomnya lebih lebar (Bos 2026-12-31). Tutup kolom =
            // home balik.
            if (!showAddress) {
                Surface(
                    onClick = onBack, shape = CircleShape,
                    color = WebHeaderSurface,
                    border = BorderStroke(1.dp, WebHeaderBorder),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        // Home + titik tiga dynamic/aksen kayak
                        // pencarian, biar seragam (Bos 2026-12-31).
                        Icon(Icons.Filled.Home, "Kembali",
                            tint = accent,
                            modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            Box {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = WebHeaderSurface,
                    border = BorderStroke(1.dp, WebHeaderBorder),
                    modifier = Modifier.clickable {
                        switcherMenuExpanded = !switcherMenuExpanded
                    }
                ) {
                    // Kolom pencarian muncul = nama + chevron sembunyi,
                    // yang tampil cuma avatar, biar kolomnya longgar
                    // (Bos 2026-12-31). Tutup kolom = balik semula.
                    Row(
                        Modifier.height(44.dp).padding(
                            start = 6.dp,
                            end = if (showAddress) 6.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        WebAccountAvatar(active?.name ?: "?", 32.dp)
                        if (!showAddress) {
                            Spacer(Modifier.width(8.dp))
                            Text(active?.name ?: "Belum ada akun",
                                color = WebHeaderText, fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp))
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.KeyboardArrowDown, "Pindah akun",
                                tint = WebHeaderMuted,
                                modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
            // Kolom alamat keluar di SAMPING ikon pencarian, sebaris
            // header, bukan di bawah header (Bos 2026-12-31).
            if (showAddress) {
                // BasicTextField, bukan OutlinedTextField: yang itu
                // tinggi bawaannya lebih dari 44dp, dipaksa 44dp teks
                // alamatnya kepotong atas-bawah nggak kebaca
                // (laporan Bos 2026-12-31). Kolom ini 44dp pas
                // sebaris header, teks di tengah kebaca penuh.
                BasicTextField(
                    address, { address = it },
                    Modifier.weight(1f).padding(start = 8.dp)
                        .height(44.dp).focusRequester(addressFocus)
                        .clip(FieldShape)
                        .background(WebHeaderSurface)
                        .border(1.dp, WebHeaderBorder, FieldShape)
                        .padding(start = 12.dp, end = 4.dp),
                    singleLine = true,
                    textStyle = TextStyle(color = WebHeaderText,
                        fontSize = 14.sp),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        val url = normalizeUrl(address)
                        address = url
                        showAddress = false
                        webView?.loadUrl(url)
                    }),
                    decorationBox = { inner ->
                        // Ikon salin dikecilin, masuk DI DALAM kolom
                        // URL di dalam border-nya (Bos 2026-12-31).
                        Row(verticalAlignment =
                                Alignment.CenterVertically) {
                            Box(Modifier.weight(1f),
                                contentAlignment =
                                    Alignment.CenterStart) {
                                if (address.isEmpty())
                                    Text("Alamat web", maxLines = 1,
                                        color = WebHeaderMuted,
                                        fontSize = 14.sp)
                                inner()
                            }
                            IconButton(onClick = {
                                val url = address.ifBlank {
                                    webView?.url ?: "" }
                                if (url.isNotBlank()) {
                                    val cm = ctx.getSystemService(
                                        Context.CLIPBOARD_SERVICE)
                                        as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData
                                        .newPlainText("URL", url))
                                }
                            }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Filled.ContentCopy,
                                    "Salin URL", tint = accent,
                                    modifier = Modifier.size(16.dp))
                            }
                        }
                    })
            } else {
                Spacer(Modifier.weight(1f))
            }
            IconButton(onClick = { showAddress = !showAddress },
                modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.Search, "Cari / alamat web",
                    tint = accent, modifier = Modifier.size(24.dp))
            }
            // Refresh pindah masuk menu titik tiga, tempatnya di
            // header diganti bookmark tersimpan (Bos 2026-12-31):
            // ketuk membuka panel judul bookmark, ketuk judul
            // langsung ke tujuan. Titik tiga ikut sembunyi pas
            // pencarian diklik, balik pas ditutup.
            if (!showAddress) {
                IconButton(onClick = { showBookmarks = true },
                    modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Bookmark, "Bookmark tersimpan",
                        tint = accent, modifier = Modifier.size(24.dp))
                }
            Box {
                IconButton(onClick = { overflowMenuExpanded = true },
                    modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.MoreVert, "Menu akun",
                        tint = accent, modifier = Modifier.size(24.dp))
                }
                DropdownMenu(
                    expanded = overflowMenuExpanded,
                    onDismissRequest = { overflowMenuExpanded = false },
                    containerColor = WebHeaderMenu,
                    modifier = Modifier.border(1.dp, WebHeaderBorder,
                        RoundedCornerShape(16.dp))
                ) {
                    DropdownMenuItem(
                        text = { Text("Pindah akun cepat", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            switcherMenuExpanded = true
                        })
                    DropdownMenuItem(
                        text = { Text("Muat ulang", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            webView?.reload()
                        })
                    DropdownMenuItem(
                        text = { Text("Simpan bookmark", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            webView?.url?.let { url ->
                                addBookmark(ctx, webView?.title, url)
                            }
                        })
                    DropdownMenuItem(
                        text = { Text("Password tersimpan", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            showPasswords = true
                        })
                    DropdownMenuItem(
                        text = { Text("Buka di browser", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            webView?.url?.takeIf { it.isNotBlank() }?.let { url ->
                                runCatching {
                                    ctx.startActivity(Intent(
                                        Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            }
                        })
                    DropdownMenuItem(
                        text = { Text("Salin URL", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            webView?.url?.takeIf { it.isNotBlank() }?.let { url ->
                                val cm = ctx.getSystemService(
                                    Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(
                                    ClipData.newPlainText("URL", url))
                            }
                        })
                    DropdownMenuItem(
                        text = { Text("Kembali", color = WebHeaderText) },
                        onClick = {
                            overflowMenuExpanded = false
                            onBack()
                        })
                }
            }
            }
        }
        // Daftar bookmark di bawah URL dihapus (Bos 2026-12-31):
        // bookmark cuma satu, panel dari ikon bookmark header saja.
        if (!multiProfile) {
            Text(
                "WebView HP ini tidak mendukung profil terpisah, " +
                    "sesi web antar akun bisa tercampur.",
                color = Color(0xFFFF8A80), fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = accent, trackColor = WebHeaderBg)
        }
        if (active == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Tambah akun dulu buat buka Web", color = Muted)
            }
        } else {
            // key per akun: pindah akun = WebView baru, profil akun itu
            // dipasang sebelum load pertama, cookie tidak tembus.
            // Box weight(1f) kayak YouAi: tinggi WebView pasti sisa layar.
            Box(Modifier.fillMaxWidth().weight(1f)) {
            key(active.id, epoch) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        EmaiWebViews.getOrCreate(
                            c, active, multiProfile,
                            onProgress = { progress = it },
                            onPageFinished = { url, _, view ->
                                address = url
                                saveUrl(ctx, active.id, url)
                                // Isi otomatis cuma host persis sama
                                // + https; script tangkap login selalu
                                // dipasang, simpan tetap minta izin.
                                val host = hostOf(url)
                                val saved = host?.let { h ->
                                    loadPasswords(ctx).firstOrNull {
                                        it.accId == active.id &&
                                            it.host == h } }
                                view.evaluateJavascript(
                                    passwordScript(saved?.username,
                                        saved?.password), null)
                                if (multiProfile) runCatching {
                                    ProfileStore.getInstance()
                                        .getProfile(active.id)
                                        ?.cookieManager?.flush()
                                } else CookieManager.getInstance().flush()
                            },
                            onRendererGone = { epoch++ },
                            onSavePassword = { pendingSave = it },
                        ).apply {
                            if (url.isNullOrBlank() ||
                                url == "about:blank")
                                loadUrl(lastUrl(ctx, active.id))
                            webView = this
                        }
                    },
                    update = { w ->
                        webView = w
                        w.resumeTimers()
                        w.onResume()
                    },
                    onRelease = { w ->
                        // Sesi Google akun ini disimpan sebelum pindah/
                        // tutup, biar balik tidak login ulang. WebView
                        // TIDAK di-destroy: disimpan di cache per akun
                        // kayak YouAi, dipakai lagi saat akun dibuka.
                        saveUrl(ctx, active.id,
                            w.url ?: lastUrl(ctx, active.id))
                        if (multiProfile) runCatching {
                            ProfileStore.getInstance()
                                .getProfile(active.id)
                                ?.cookieManager?.flush()
                        } else CookieManager.getInstance().flush()
                        if (webView == w) webView = null
                        w.onPause()
                        (w.parent as? ViewGroup)?.removeView(w)
                    }
                )
            }
            }
        }
    }
    // Daftar akun 2 kolom persis daftar akun email di MainActivity
    // (panel 240dp, tinggi maks 240dp sisanya scroll, strip penutup,
    // pil aksen pas nama akun aktif, nama doang). Dropdown manjang
    // full layar dibuang atas perintah Bos 2026-12-31.
    if (switcherMenuExpanded) {
        // Klik objek lain / di luar panel = panel nutup sendiri,
        // nggak manual (Bos 2026-12-31).
        Box(
            Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { switcherMenuExpanded = false }
        )
        Box(
            Modifier.align(Alignment.TopStart)
                .padding(start = 10.dp, top = 64.dp)
                .width(240.dp)
                .clip(FieldShape).background(Panel).padding(8.dp)
        ) {
            Column(Modifier.heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())) {
                Box(
                    Modifier.fillMaxWidth().height(20.dp)
                        .clickable { switcherMenuExpanded = false },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.width(34.dp).height(4.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xFF4A4270))
                    )
                }
                Spacer(Modifier.height(4.dp))
                accounts.chunked(2).forEach { row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        row.forEach { acc ->
                            val on = acc.id == active?.id
                            Column(
                                Modifier.weight(1f).clickable {
                                    switcherMenuExpanded = false
                                    if (!on) onPickAccount(acc)
                                }
                            ) {
                                Box(
                                    Modifier.clip(RoundedCornerShape(99.dp))
                                        .background(
                                            if (on) accent
                                            else Color.Transparent)
                                        .padding(horizontal = 4.dp,
                                            vertical = 4.dp)
                                ) {
                                    Text(acc.name,
                                        fontSize = 13.sp, lineHeight = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (on) Bg else Txt,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                if (accounts.isEmpty())
                    Text("Belum ada akun", color = Muted, fontSize = 12.sp)
            }
        }
    }
    if (showBookmarks) {
        WebLinkPanel(
            links = remember(bookmarkEpoch) { loadLinks(ctx, "bookmarks") },
            emptyText = "Belum ada bookmark. Simpan dari menu titik tiga.",
            onPick = { link ->
                showBookmarks = false
                address = link.url
                webView?.loadUrl(link.url)
            },
            onLongPick = { link -> editing = link },
            onClose = { showBookmarks = false })
    }
    // Tawaran simpan password sesudah submit login (Bos
    // 2026-12-31): tidak simpan diam-diam.
    pendingSave?.let { pw ->
        AlertDialog(
            onDismissRequest = { pendingSave = null },
            containerColor = Panel,
            title = { Text("Simpan password?", color = Txt) },
            text = { Text("${pw.host}\n${pw.username}",
                color = Muted, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    upsertPassword(ctx, pw)
                    pwEpoch++
                    pendingSave = null
                }) { Text("Simpan", color = accent) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSave = null }) {
                    Text("Jangan", color = Muted)
                }
            })
    }
    // Daftar password tersimpan akun aktif: ketuk = lihat/sembunyi,
    // Hapus buat buang. Isinya terenkripsi Keystore.
    if (showPasswords) {
        val mine = remember(pwEpoch, active?.id) {
            loadPasswords(ctx).filter { it.accId == active?.id } }
        var shown by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showPasswords = false },
            containerColor = Panel,
            title = { Text("Password tersimpan", color = Txt) },
            text = {
                Column(Modifier.heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())) {
                    if (mine.isEmpty())
                        Text("Belum ada. Login situs dulu, nanti " +
                            "ditawari simpan.", color = Muted,
                            fontSize = 12.sp)
                    mine.forEach { pw ->
                        val key = pw.host + "|" + pw.username
                        Row(Modifier.fillMaxWidth()
                            .clickable {
                                shown = if (shown == key) null else key }
                            .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(pw.host, color = Txt, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(pw.username, color = Muted,
                                    fontSize = 12.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(if (shown == key) pw.password
                                    else "••••••••", color = Muted,
                                    fontSize = 12.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = {
                                deletePassword(ctx, pw)
                                pwEpoch++
                            }) { Text("Hapus",
                                color = Color(0xFFFF8A80)) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPasswords = false }) {
                    Text("Tutup", color = accent)
                }
            })
    }
    // Dialog edit bookmark: judul + URL bisa diubah, Hapus buat
    // buang bookmark tes (Bos 2026-12-31).
    editing?.let { link ->
        var editTitle by remember(link.url) { mutableStateOf(link.title) }
        var editUrl by remember(link.url) { mutableStateOf(link.url) }
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = Panel,
            title = { Text("Edit bookmark", color = Txt) },
            text = {
                Column {
                    OutlinedTextField(
                        editTitle, { editTitle = it },
                        label = { Text("Judul") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        editUrl, { editUrl = it },
                        label = { Text("URL") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    updateBookmark(ctx, link.url, editTitle.trim(),
                        normalizeUrl(editUrl))
                    bookmarkEpoch++
                    editing = null
                }) { Text("Simpan", color = accent) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        removeBookmark(ctx, link.url)
                        bookmarkEpoch++
                        editing = null
                    }) { Text("Hapus", color = Color(0xFFFF8A80)) }
                    TextButton(onClick = { editing = null }) {
                        Text("Batal", color = Muted)
                    }
                }
            })
    }
    }
}
