package com.vijendra.client

import android.annotation.SuppressLint
import android.content.Intent
import android.app.DownloadManager
import android.os.Environment
import android.widget.*
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import androidx.appcompat.app.AlertDialog
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("server", MODE_PRIVATE) }
    private var base = ""
    private var dialog: AlertDialog? = null
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            prefs.edit().putBoolean("monitor", false).apply()
            HealthJob.configure(this, false)
            Toast.makeText(this, "Alerts off. Allow notifications to enable them.", Toast.LENGTH_LONG).show()
        }
    }
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (WebView.getCurrentWebViewPackage() == null) {
            setContentView(TextView(this).apply {
                text = "Enable or update Android System WebView, then reopen Vijendra."
                setPadding(48, 128, 48, 48)
            })
            return
        }
        webView = WebView(this).apply {
            // Early Android 10 WebView builds can lose entire tiles during GPU rasterization.
            val version = WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
            if (version != null && version < 80) setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString += " VijendraClient/2"
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val target = request.url.toString()
                    if (request.isForMainFrame && target.substringBefore('?').trimEnd('/') == "$base/connection") {
                        settingsDialog()
                        return true
                    }
                    return !target.startsWith("$base/files/")
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && !isFinishing) settingsDialog(true)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame && response.statusCode >= 502 && !isFinishing) settingsDialog(true)
                }
            }
            setDownloadListener { url, _, _, _, _ ->
                if (!url.startsWith("$base/files/")) return@setDownloadListener
                val uri = Uri.parse(url)
                val name = uri.lastPathSegment ?: return@setDownloadListener
                if (name == "." || name == ".." || '/' in name) return@setDownloadListener
                val cookie = CookieManager.getInstance().getCookie(url) ?: return@setDownloadListener
                runCatching {
                    val download = DownloadManager.Request(uri).addRequestHeader("Cookie", cookie)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    getSystemService(DownloadManager::class.java).enqueue(download)
                }.onFailure { Toast.makeText(context, "Download unavailable", Toast.LENGTH_LONG).show() }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = callback
                    val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    return try {
                        filePickerLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        filePathCallback = null
                        false
                    }
                }
            }
        }
        val root = FrameLayout(this).apply {
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        }

        root.addView(webView)
        setContentView(root)
        base = prefs.getString("url", "").orEmpty()
        if (base.isEmpty()) settingsDialog() else webView.loadUrl("$base/")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("typeof handleBack === 'function' && handleBack()") {
                    if (it != "true") finish()
                }
            }
        })
    }

    private fun settingsDialog(unreachable: Boolean = false) {
        if (dialog?.isShowing == true || isDestroyed) return
        val address = EditText(this).apply {
            hint = "LAN IP, Static Public IP, IP:port, domain or https://"
            setText(
                if (base.startsWith("https://")) base
                else base.removePrefix("http://").removeSuffix(":8080")
            )
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val monitor = CheckBox(this).apply {
            text = "Alert after two missed checks (Wi-Fi or mobile data)"
            isChecked = prefs.getBoolean("monitor", false)
        }
        val foundHeader = TextView(this).apply {
            text = "Scanning your Wi-Fi for servers…"
            textSize = 13f
            setPadding(0, 0, 0, 8)
        }
        val foundList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val foundSet = LinkedHashMap<String, String>()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(foundHeader)
            addView(foundList)
            addView(address)
            addView(monitor)
        }
        val box = AlertDialog.Builder(this)
            .setTitle(if (unreachable) "Server unreachable" else "Connect to PocketNAS")
            .setMessage((if (unreachable) "Check Wi-Fi or mobile data, and unlock the server after a restart. " else "") +
                "Tap a server found on Wi-Fi, or enter a static public IP, IP:port, Tailscale 100.x.x.x, domain, or https:// URL.")
            .setView(panel).setPositiveButton("Connect", null)
            .setNegativeButton(if (base.isEmpty() || unreachable) "Exit" else "Cancel") { _, _ ->
                stopDiscovery()
                if (base.isEmpty() || unreachable) finish()
            }.setOnCancelListener {
                stopDiscovery()
                if (base.isEmpty() || unreachable) finish()
            }.show()
        dialog = box
        startDiscovery { foundName, foundIp, foundPort ->
            runOnUiThread {
                if (!box.isShowing) return@runOnUiThread
                val key = "$foundIp:$foundPort"
                if (foundSet.containsKey(key)) return@runOnUiThread
                foundSet[key] = foundName
                foundHeader.text = "Available servers (${foundSet.size}):"
                val btn = Button(this).apply {
                    text = "$foundName ($key)"
                    isAllCaps = false
                    setOnClickListener {
                        val newBase = "http://$foundIp:$foundPort"
                        val changed = newBase != base
                        base = newBase
                        address.setText(foundIp)
                        val enabled = monitor.isChecked
                        prefs.edit().putString("url", base).putBoolean("monitor", enabled).putInt("misses", 0).apply()
                        HealthJob.configure(this@MainActivity, enabled)
                        if (enabled && android.os.Build.VERSION.SDK_INT >= 33) {
                            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                        stopDiscovery()
                        box.dismiss()
                        if (changed || unreachable) webView.loadUrl("$base/")
                    }
                }
                foundList.addView(btn)
            }
        }
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newBase = parseServerUrl(address.text.toString())
            if (newBase == null) {
                address.error = "Enter a valid IP, IP:port, domain, or http(s):// URL"
                return@setOnClickListener
            }
            stopDiscovery()
            val changed = newBase != base
            base = newBase
            val enabled = monitor.isChecked
            prefs.edit().putString("url", base).putBoolean("monitor", enabled).putInt("misses", 0).apply()
            HealthJob.configure(this, enabled)
            if (enabled && android.os.Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            box.dismiss()
            if (changed || unreachable) webView.loadUrl("$base/")
        }
    }

    companion object {
        internal fun parseServerUrl(rawInput: String): String? {
            val raw = rawInput.trim().trimEnd('/')
            if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return null

            val explicitScheme: String?
            val authorityAndPath: String
            when {
                raw.startsWith("https://", ignoreCase = true) -> {
                    explicitScheme = "https"
                    authorityAndPath = raw.substring(8)
                }
                raw.startsWith("http://", ignoreCase = true) -> {
                    explicitScheme = "http"
                    authorityAndPath = raw.substring(7)
                }
                raw.contains("://") -> return null
                else -> {
                    explicitScheme = null
                    authorityAndPath = raw
                }
            }

            if (authorityAndPath.isEmpty() || authorityAndPath.contains('?') || authorityAndPath.contains('#')) return null
            val authority = authorityAndPath.substringBefore('/').trimEnd('/')
            if (authority.isEmpty() || authority.contains('@')) return null

            // Reject any path suffix other than root so base URL stays origin-clean
            if (authorityAndPath.contains('/')) return null

            val host: String
            val port: Int?
            val colonIdx = authority.lastIndexOf(':')
            if (colonIdx > 0) {
                host = authority.substring(0, colonIdx)
                val portStr = authority.substring(colonIdx + 1)
                val parsedPort = portStr.toIntOrNull() ?: return null
                if (parsedPort !in 1..65535) return null
                port = parsedPort
            } else {
                if (colonIdx == 0) return null
                host = authority
                port = null
            }

            if (!isValidHost(host)) return null

            val scheme = explicitScheme ?: "http"
            return when {
                port != null -> "$scheme://$host:$port"
                scheme == "https" -> "https://$host"
                else -> "http://$host:8080"
            }
        }

        private fun isValidHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            if (host.equals("localhost", ignoreCase = true)) return true
            val isNumericIpv4Candidate = host.all { it.isDigit() || it == '.' }
            if (isNumericIpv4Candidate) {
                val octets = host.split('.')
                if (octets.size != 4) return false
                return octets.all { part ->
                    part.isNotEmpty() && part.length <= 3 &&
                        (part.length == 1 || !part.startsWith('0')) &&
                        (part.toIntOrNull() ?: -1) in 0..255
                }
            }
            val labels = host.split('.')
            if (labels.any { it.isEmpty() || it.length > 63 }) return false
            val labelRegex = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?$")
            return labels.all { labelRegex.matches(it) }
        }
    }

    private fun startDiscovery(onFound: (String, String, Int) -> Unit) {
        stopDiscovery()
        runCatching {
            val mgr = getSystemService(NSD_SERVICE) as NsdManager
            nsdManager = mgr
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("_pocketnas._tcp")) {
                        runCatching {
                            mgr.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                    val host = serviceInfo.host?.hostAddress ?: return
                                    onFound(serviceInfo.serviceName ?: "PocketNAS", host, serviceInfo.port)
                                }
                            })
                        }
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { stopDiscovery() }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { stopDiscovery() }
            }
            discoveryListener = listener
            mgr.discoverServices("_pocketnas._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsdManager?.stopServiceDiscovery(listener) }
    }

    override fun onDestroy() {
        stopDiscovery()
        dialog?.dismiss()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
