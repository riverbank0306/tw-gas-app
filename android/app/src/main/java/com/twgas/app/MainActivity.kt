package com.twgas.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var lastDownloadedUrl: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestRuntimePermissions()
        AlarmScheduler.scheduleDaily18(this)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = true
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("geo:") ||
                    url.startsWith("google.navigation:") ||
                    url.startsWith("https://www.google.com/maps") ||
                    url.startsWith("https://www.cpc.com.tw") ||
                    url.startsWith("https://github.com")
                ) {
                    launchExternalUri(url, preferMapsPackage = url.contains("google.com/maps"))
                    return true
                }
                return false
            }
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/www/index.html")
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
    }

    private fun openWithRedirects(urlStr: String, acceptHeader: String? = null): HttpURLConnection {
        var currentUrl = urlStr
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "TwGasApp/${BuildConfig.VERSION_NAME}")
                if (acceptHeader != null) setRequestProperty("Accept", acceptHeader)
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
            } else {
                return conn
            }
        }
        throw RuntimeException("重導向次數過多")
    }

    private fun launchExternalUri(primaryUri: String, fallbackUrl: String = primaryUri, preferMapsPackage: Boolean = true) {
        runOnUiThread {
            if (preferMapsPackage) {
                try {
                    val mapsIntent = Intent(Intent.ACTION_VIEW, Uri.parse(primaryUri)).apply {
                        setPackage("com.google.android.apps.maps")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(mapsIntent)
                    return@runOnUiThread
                } catch (_: Exception) {
                    // 未安裝 Google Maps 或 URI 不相容時，改由系統預設開啟網頁版
                }
            }
            try {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(webIntent)
            } catch (e: Exception) {
                webView.evaluateJavascript(
                    "window.onToast(${JSONObject.quote("無法開啟地圖：${e.message}")});",
                    null
                )
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                webView.evaluateJavascript(
                    "window.onToast(${JSONObject.quote("請開啟「允許安裝未知應用程式」，返回後再點一次「直接下載並覆蓋更新」")});",
                    null
                )
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                return@runOnUiThread
            }

            val uri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun getAppVersionInfo(): String {
            return JSONObject().apply {
                put("versionName", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
                put("repo", BuildConfig.GITHUB_REPO)
                put("stationsUrl", BuildConfig.STATIONS_JSON_URL)
            }.toString()
        }

        @JavascriptInterface
        fun fetchOilPrices() {
            CoroutineScope(Dispatchers.IO).launch {
                val json = OilDataFetcher.fetchAllAsJson().toString()
                runOnUiThread {
                    webView.evaluateJavascript("window.onOilPricesLoaded(${JSONObject.quote(json)});", null)
                }
            }
        }

        @JavascriptInterface
        fun fetchStations(forceRefresh: Boolean) {
            CoroutineScope(Dispatchers.IO).launch {
                val cacheFile = File(filesDir, "stations_cache.json")
                var jsonText = ""
                if (!forceRefresh && cacheFile.exists() && cacheFile.length() > 100) {
                    jsonText = cacheFile.readText(Charsets.UTF_8)
                    runOnUiThread {
                        webView.evaluateJavascript("window.onStationsLoaded(${JSONObject.quote(jsonText)});", null)
                    }
                }
                try {
                    val conn = openWithRedirects(BuildConfig.STATIONS_JSON_URL)
                    if (conn.responseCode == 200) {
                        val fresh = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        if (fresh.contains("\"stations\"")) {
                            cacheFile.writeText(fresh, Charsets.UTF_8)
                            jsonText = fresh
                            runOnUiThread {
                                webView.evaluateJavascript("window.onStationsLoaded(${JSONObject.quote(jsonText)});", null)
                            }
                        }
                    } else if (jsonText.isEmpty()) {
                        val err = JSONObject().put(
                            "error",
                            "尚未取得站點清單（HTTP ${conn.responseCode}），請確認已執行「2. Update Gas Stations」並啟用 GitHub Pages（/docs）"
                        ).toString()
                        runOnUiThread {
                            webView.evaluateJavascript("window.onStationsLoaded(${JSONObject.quote(err)});", null)
                        }
                    }
                    conn.disconnect()
                } catch (e: Exception) {
                    if (jsonText.isEmpty()) {
                        val err = JSONObject().put("error", "下載站點失敗：${e.message}").toString()
                        runOnUiThread {
                            webView.evaluateJavascript("window.onStationsLoaded(${JSONObject.quote(err)});", null)
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun checkAppUpdate(manual: Boolean) {
            CoroutineScope(Dispatchers.IO).launch {
                val res = JSONObject().apply {
                    put("manual", manual)
                    put("currentVersion", BuildConfig.VERSION_NAME)
                    put("currentCode", BuildConfig.VERSION_CODE)
                    put("hasUpdate", false)
                }
                try {
                    val apiUrl = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
                    val conn = openWithRedirects(apiUrl, "application/vnd.github+json")
                    if (conn.responseCode == 200) {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val rel = JSONObject(body)
                        val tag = rel.optString("tag_name", "")
                        val latestCode = tag.substringAfterLast(".", "0").filter { it.isDigit() }.toIntOrNull() ?: 0
                        val assets = rel.optJSONArray("assets")
                        var apkUrl = ""
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.getJSONObject(i)
                                if (a.optString("name", "").endsWith(".apk")) {
                                    apkUrl = a.optString("browser_download_url", "")
                                    break
                                }
                            }
                        }
                        res.put("latestVersion", tag.removePrefix("v"))
                        res.put("latestCode", latestCode)
                        res.put("apkUrl", apkUrl)
                        res.put("hasUpdate", latestCode > BuildConfig.VERSION_CODE && apkUrl.isNotBlank())
                    } else {
                        res.put("error", "查無發行版本（HTTP ${conn.responseCode}）")
                    }
                    conn.disconnect()
                } catch (e: Exception) {
                    res.put("error", "檢查更新失敗：${e.message}")
                }
                val jsonStr = res.toString()
                runOnUiThread {
                    webView.evaluateJavascript("window.onUpdateCheckResult(${JSONObject.quote(jsonStr)});", null)
                }
            }
        }

        @JavascriptInterface
        fun downloadAndInstallUpdate(apkUrl: String) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val outFile = File(cacheDir, "tw-gas-update.apk")
                    if (lastDownloadedUrl == apkUrl && outFile.exists() && outFile.length() > 100_000) {
                        runOnUiThread {
                            webView.evaluateJavascript("window.onUpdateProgress(100, '啟動覆蓋安裝程式...');", null)
                        }
                        launchApkInstaller(outFile)
                        return@launch
                    }

                    runOnUiThread {
                        webView.evaluateJavascript("window.onUpdateProgress(5, '正在連線下載新版 APK...');", null)
                    }
                    val conn = openWithRedirects(apkUrl)
                    if (conn.responseCode != 200) {
                        conn.disconnect()
                        throw RuntimeException("下載失敗（HTTP ${conn.responseCode}）")
                    }

                    val total = conn.contentLengthLong
                    var downloaded = 0L
                    var lastPct = -1

                    conn.inputStream.use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(5, 99)
                                    if (pct != lastPct && pct % 5 == 0) {
                                        lastPct = pct
                                        runOnUiThread {
                                            webView.evaluateJavascript(
                                                "window.onUpdateProgress($pct, '下載中 ${pct}%...');",
                                                null
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    conn.disconnect()
                    lastDownloadedUrl = apkUrl

                    runOnUiThread {
                        webView.evaluateJavascript("window.onUpdateProgress(100, '下載完成，啟動更新安裝...');", null)
                    }
                    launchApkInstaller(outFile)
                } catch (e: Exception) {
                    val msg = "直接下載失敗：${e.message}，改以瀏覽器開啟下載"
                    runOnUiThread {
                        webView.evaluateJavascript("window.onUpdateProgress(-1, ${JSONObject.quote(msg)});", null)
                    }
                    launchExternalUri(apkUrl, preferMapsPackage = false)
                }
            }
        }

        @JavascriptInterface
        fun testNotification() {
            CoroutineScope(Dispatchers.IO).launch {
                val ok = OilPriceAlarmReceiver.checkAndNotify(this@MainActivity, forceTest = true)
                val msg = if (ok) "已發送測試通知，請下拉狀態列查看！" else "讀取中油新聞稿失敗，請確認網路連線。"
                runOnUiThread {
                    webView.evaluateJavascript("window.onToast(${JSONObject.quote(msg)});", null)
                }
            }
        }

        @JavascriptInterface
        fun canScheduleExact(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.canScheduleExactAlarms()
            } else {
                true
            }
        }

        @JavascriptInterface
        fun openExactAlarmSettings() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:$packageName")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
            }
        }

        @JavascriptInterface
        fun openInGoogleMaps(lat: Double, lng: Double, name: String, addr: String) {
            // 優先用「站名 + 官方地址」開啟 Google Maps 官方地標卡（直接看到 Google 最新營業時間、評論、街景與精確位置）
            val queryText = when {
                name.isNotBlank() && addr.isNotBlank() -> "$name $addr"
                name.isNotBlank() -> "$name $lat,$lng"
                else -> "$lat,$lng"
            }
            val url = "https://www.google.com/maps/search/?api=1&query=${Uri.encode(queryText)}"
            launchExternalUri(primaryUri = url, fallbackUrl = url, preferMapsPackage = true)
        }

        @JavascriptInterface
        fun openNavigation(lat: Double, lng: Double, name: String) {
            val navUri = "google.navigation:q=$lat,$lng"
            val webUrl = "https://www.google.com/maps/dir/?api=1&destination=$lat,$lng"
            launchExternalUri(primaryUri = navUri, fallbackUrl = webUrl, preferMapsPackage = true)
        }
    }
}
