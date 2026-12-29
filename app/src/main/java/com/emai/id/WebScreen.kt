package com.emai.id

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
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
private fun webPrefs(ctx: Context) =
    ctx.getSharedPreferences("emai_web", Context.MODE_PRIVATE)

private fun lastUrl(ctx: Context, accId: String): String =
    webPrefs(ctx).getString("url|$accId", null)
        ?: "https://www.google.com"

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

    BackHandler {
        val w = webView
        if (w != null && w.canGoBack()) w.goBack() else onBack()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali", tint = Txt,
                modifier = Modifier.size(22.dp).clickable { onBack() })
            Column(Modifier.weight(1f)) {
                Text("Web", color = Txt, fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    active?.let { "${it.name} • ${it.email}" } ?: "Belum ada akun",
                    color = Muted, fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Filled.Refresh, "Muat ulang", tint = accent,
                modifier = Modifier.size(22.dp).clickable { webView?.reload() })
        }
        // Pilih akun: baris pil bisa scroll, akun aktif ditandai.
        // Bukan dropdown, bukan list di beranda.
        if (accounts.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                accounts.forEach { acc ->
                    val isActive = acc.id == active?.id
                    Box(
                        Modifier.clip(RoundedCornerShape(14.dp))
                            .background(if (isActive) accent else Panel)
                            .clickable { if (!isActive) onPickAccount(acc) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            if (isActive) "${acc.name} (Aktif)" else acc.name,
                            color = if (isActive) Bg else Txt,
                            fontSize = 13.sp,
                            fontWeight = if (isActive) FontWeight.Bold
                            else FontWeight.Normal,
                            maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (!multiProfile) {
            Text(
                "WebView HP ini tidak mendukung profil terpisah, " +
                    "sesi web antar akun bisa tercampur.",
                color = Color(0xFFFF8A80), fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(8.dp))
        }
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
                webView?.loadUrl(url)
            }))
        if (progress in 1..99) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                color = accent, trackColor = Panel)
        }
        Spacer(Modifier.height(10.dp))
        if (active == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Tambah akun dulu buat buka Web", color = Muted)
            }
        } else {
            // key per akun: pindah akun = WebView baru, profil akun itu
            // dipasang sebelum load pertama, cookie tidak tembus.
            key(active.id) {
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
                            loadUrl(lastUrl(ctx, active.id))
                        }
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
                        w.stopLoading()
                        w.destroy()
                    }
                )
            }
        }
    }
}
