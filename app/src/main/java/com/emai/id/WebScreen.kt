package com.emai.id

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
// Warna header persis YouAi ui/WebViewScreen.kt (Bos 2026-12-30:
// samain UI WebView EmAil kayak YouAi, ambil dari kode aslinya).
private val WebHeaderBg = Color(0xFF1E2126)
private val WebHeaderSurface = Color(0xFF26292E)
private val WebHeaderBorder = Color(0xFF2E3238)
private val WebHeaderText = Color(0xFFF7F7F5)
private val WebHeaderMuted = Color(0xFF8A948D)
private val WebHeaderMenu = Color(0xFF141816)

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

private fun normalizeUrl(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return "https://www.google.com"
    return if (t.startsWith("http://") || t.startsWith("https://")) t
    else if (t.contains(".") && !t.contains(" ")) "https://$t"
    else "https://www.google.com/search?q=" +
        java.net.URLEncoder.encode(t, "UTF-8")
}

@SuppressLint("SetJavaScriptEnabled")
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
    var lastLoadAttempt by remember(active?.id, epoch) { mutableStateOf(0L) }

    BackHandler {
        val w = webView
        if (w != null && w.canGoBack()) w.goBack() else onBack()
    }

    var switcherMenuExpanded by remember(active?.id) { mutableStateOf(false) }
    var overflowMenuExpanded by remember(active?.id) { mutableStateOf(false) }
    var showAddress by remember(active?.id) { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // Header persis YouAi: bar gelap #1E2126, home bulat | pill akun
        // (avatar, nama, chevron dropdown) | cari, refresh, menu titik-tiga.
        Row(
            Modifier.fillMaxWidth().background(WebHeaderBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = onBack, shape = CircleShape,
                color = WebHeaderSurface,
                border = BorderStroke(1.dp, WebHeaderBorder),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Home, "Kembali",
                        tint = WebHeaderText, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(8.dp))
            Box {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = WebHeaderSurface,
                    border = BorderStroke(1.dp, WebHeaderBorder),
                    modifier = Modifier.clickable { switcherMenuExpanded = true }
                ) {
                    Row(
                        Modifier.height(44.dp).padding(start = 6.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        WebAccountAvatar(active?.name ?: "?", 32.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(active?.name ?: "Belum ada akun",
                            color = WebHeaderText, fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp))
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Filled.KeyboardArrowDown, "Pindah akun",
                            tint = WebHeaderMuted, modifier = Modifier.size(20.dp))
                    }
                }
                DropdownMenu(
                    expanded = switcherMenuExpanded,
                    onDismissRequest = { switcherMenuExpanded = false },
                    containerColor = WebHeaderMenu,
                    modifier = Modifier.border(1.dp, WebHeaderBorder,
                        RoundedCornerShape(16.dp))
                ) {
                    accounts.forEach { acc ->
                        val isCurrent = acc.id == active?.id
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (isCurrent) "${acc.name} (Aktif)"
                                    else acc.name,
                                    color = if (isCurrent) accent
                                    else WebHeaderText)
                            },
                            leadingIcon = { WebAccountAvatar(acc.name, 28.dp) },
                            onClick = {
                                switcherMenuExpanded = false
                                if (!isCurrent) onPickAccount(acc)
                            })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { showAddress = !showAddress },
                modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.Search, "Cari / alamat web",
                    tint = accent, modifier = Modifier.size(24.dp))
            }
            IconButton(onClick = {
                val w = webView
                val acc = active
                // Blank/about:blank tidak bisa di-reload, load alamat
                // terakhir akun ini (atau Google) dari awal.
                if (w != null && acc != null &&
                    (w.url.isNullOrBlank() || w.url == "about:blank"))
                    w.loadUrl(lastUrl(ctx, acc.id))
                else w?.reload()
            },
                modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.Refresh, "Muat ulang halaman",
                    tint = WebHeaderText, modifier = Modifier.size(24.dp))
            }
            Box {
                IconButton(onClick = { overflowMenuExpanded = true },
                    modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.MoreVert, "Menu akun",
                        tint = WebHeaderText, modifier = Modifier.size(24.dp))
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
        if (!multiProfile) {
            Text(
                "WebView HP ini tidak mendukung profil terpisah, " +
                    "sesi web antar akun bisa tercampur.",
                color = Color(0xFFFF8A80), fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        // Kolom alamat muncul dari ikon cari, kayak header YouAi yang
        // tidak punya kolom alamat tetap.
        if (showAddress) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                address, { address = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Alamat web") }, singleLine = true,
                shape = FieldShape, colors = fieldColors(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    val url = normalizeUrl(address)
                    address = url
                    showAddress = false
                    webView?.loadUrl(url)
                }))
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
                        WebView(c).apply {
                            if (multiProfile) {
                                val profile = ProfileStore.getInstance()
                                    .getOrCreateProfile(active.id)
                                WebViewCompat.setProfile(this, active.id)
                                profile.cookieManager.setAcceptCookie(true)
                                profile.cookieManager
                                    .setAcceptThirdPartyCookies(this, true)
                            } else {
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance()
                                    .setAcceptThirdPartyCookies(this, true)
                            }
                            // Buang penanda "; wv" biar login Google di
                            // WebView tidak langsung ditolak.
                            settings.userAgentString =
                                settings.userAgentString.replace("; wv", "")
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            webViewClient = object : WebViewClient() {
                                // Renderer mati = layar hitam blank. Buat
                                // ulang WebView (epoch naik), jangan diam.
                                override fun onRenderProcessGone(
                                    view: WebView,
                                    detail: android.webkit.RenderProcessGoneDetail
                                ): Boolean {
                                    epoch++
                                    return true
                                }
                                // Load gagal di frame utama jangan blank:
                                // sekali fallback ke Google.
                                override fun onReceivedError(
                                    view: WebView,
                                    request: android.webkit.WebResourceRequest,
                                    error: android.webkit.WebResourceError
                                ) {
                                    if (request.isForMainFrame &&
                                        request.url.toString() !=
                                        "https://www.google.com")
                                        view.loadUrl("https://www.google.com")
                                }
                                override fun onPageFinished(
                                    view: WebView, url: String
                                ) {
                                    address = url
                                    saveUrl(ctx, active.id, url)
                                    if (multiProfile) runCatching {
                                        ProfileStore.getInstance()
                                            .getProfile(active.id)
                                            ?.cookieManager?.flush()
                                    } else CookieManager.getInstance().flush()
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(
                                    view: WebView, newProgress: Int
                                ) { progress = newProgress }
                            }
                            webView = this
                            lastLoadAttempt = System.currentTimeMillis()
                            loadUrl(lastUrl(ctx, active.id))
                        }
                    },
                    update = { w ->
                        webView = w
                        // Jaga-jaga blank: belum ada halaman sama sekali
                        // = load alamat terakhir akun ini / Google.
                        // Jeda 3 detik biar tidak restart load yang
                        // lagi jalan (url masih about:blank sblm commit).
                        val now = System.currentTimeMillis()
                        if ((w.url.isNullOrBlank() || w.url == "about:blank") &&
                            now - lastLoadAttempt > 3000) {
                            lastLoadAttempt = now
                            w.loadUrl(lastUrl(ctx, active.id))
                        }
                        w.resumeTimers()
                        w.onResume()
                    },
                    onRelease = { w ->
                        // Sesi Google akun ini disimpan sebelum pindah/
                        // tutup, biar balik ke akun ini tidak login ulang.
                        saveUrl(ctx, active.id, w.url ?: lastUrl(ctx, active.id))
                        if (multiProfile) runCatching {
                            ProfileStore.getInstance().getProfile(active.id)
                                ?.cookieManager?.flush()
                        } else CookieManager.getInstance().flush()
                        if (webView == w) webView = null
                        w.onPause()
                        w.stopLoading()
                        (w.parent as? android.view.ViewGroup)?.removeView(w)
                        // Jangan destroy() langsung saat pindah akun:
                        // renderer bersama bisa ikut mati dan WebView
                        // akun baru jadi hitam blank (laporan Bos
                        // 2026-12-30, YouAi juga tidak destroy di sini).
                        w.postDelayed({ runCatching { w.destroy() } }, 1000)
                    }
                )
            }
            }
        }
    }
}
