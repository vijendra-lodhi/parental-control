package com.pocketnas

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Environment
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-lightweight pure-Kotlin HTTP server built on ServerSocket.
 * - Zero heavy dependencies.
 * - Near-zero CPU/RAM when idle.
 * - Supports HTTP Range requests (206 Partial Content) for smooth movie seeking.
 * - Serves bundled web assets (index.html + logo PNGs).
 * - Provides live phone endpoints: /api/status, /api/files, /api/browse,
 *   /api/category, /api/apps, /api/upload, /api/login, /api/logout.
 */
class TinyHttpServer(
    private val context: Context,
    private val port: Int = 8080,
    private val onListening: (Boolean) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    private var listener: Thread? = null
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val executor = ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, ArrayBlockingQueue(16))
        .apply { allowCoreThreadTimeOut(true) }
    private val sessions: LinkedHashSet<String> by lazy {
        val set = LinkedHashSet<String>()
        val raw = authPrefs.getString("active_sessions_json", null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { set.add(it) }
                }
            } catch (_: Exception) {}
        } else {
            // Migrate legacy StringSet if present
            authPrefs.getStringSet("active_sessions", emptySet())?.forEach { set.add(it) }
        }
        set
    }

    private val loginAttempts = ConcurrentHashMap<String, MutableList<Long>>()

    private fun isRateLimited(peerIp: String): Boolean {
        val now = System.currentTimeMillis()
        val windowStart = now - 60_000L
        val list = loginAttempts.computeIfAbsent(peerIp) { Collections.synchronizedList(mutableListOf()) }
        synchronized(list) {
            list.removeAll { it < windowStart }
            return list.size >= 10
        }
    }

    private fun recordFailedLogin(peerIp: String) {
        val now = System.currentTimeMillis()
        val list = loginAttempts.computeIfAbsent(peerIp) { Collections.synchronizedList(mutableListOf()) }
        synchronized(list) { list.add(now) }
    }

    private fun clearFailedLogins(peerIp: String) {
        loginAttempts.remove(peerIp)
    }

    private fun saveSessions() {
        val arr = JSONArray()
        synchronized(sessions) {
            while (sessions.size > 64) {
                val it = sessions.iterator()
                if (it.hasNext()) { it.next(); it.remove() }
            }
            for (token in sessions) arr.put(token)
            authPrefs.edit()
                .putString("active_sessions_json", arr.toString())
                .remove("active_sessions")
                .apply()
        }
    }

    fun invalidateSessions() {
        synchronized(sessions) { sessions.clear() }
        saveSessions()
    }

    private val authPrefs by lazy {
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val storageRoot: File by lazy {
        Environment.getExternalStorageDirectory()
    }

    private val appRoot: File by lazy {
        File(storageRoot, "PocketNAS").apply {
            File(this, "Movies").mkdirs()
            File(this, "Backups").mkdirs()
        }
    }

    private fun getUsername(): String =
        authPrefs.getString(MainActivity.KEY_USERNAME, "vijendra") ?: "vijendra"

    private fun getAccessPin(): String =
        authPrefs.getString(MainActivity.KEY_FAMILY_PIN, null).orEmpty()

    private fun isAuthorized(headers: Map<String, String>): Boolean {
        val cookie = headers["cookie"] ?: return false
        val token = cookie.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("pocketnas_session=") }
            ?.removePrefix("pocketnas_session=")
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return synchronized(sessions) { sessions.contains(token) }
    }

    private fun isTailscaleAddress(hostAddress: String?): Boolean {
        if (hostAddress == null) return false
        val parts = hostAddress.split('.')
        if (parts.size != 4) return false
        val o0 = parts[0].toIntOrNull() ?: return false
        val o1 = parts[1].toIntOrNull() ?: return false
        return o0 == 100 && o1 in 64..127
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        listener = kotlin.concurrent.thread(name = "PocketNAS-listener") {
            var delay = 1000L
            while (running.get()) {
                try {
                    ServerSocket().use { server ->
                        serverSocket = server
                        if (!running.get()) return@thread
                        server.reuseAddress = true
                        server.bind(InetSocketAddress(port))
                        delay = 1000L
                        onListening(true)
                        while (running.get()) dispatch(server.accept())
                    }
                } catch (e: Exception) {
                    if (running.get()) Log.w(TAG, "Listener unavailable, retry in ${delay}ms", e)
                } finally {
                    serverSocket = null
                    onListening(false)
                }
                if (!running.get()) break
                try { Thread.sleep(delay) } catch (_: InterruptedException) { break }
                delay = minOf(60000L, delay * 2)
            }
        }
    }

    private fun dispatch(socket: Socket) {
        val peer = socket.inetAddress
        val allowRemote = authPrefs.getBoolean(MainActivity.KEY_ALLOW_REMOTE, true)
        val isLocal = peer.isSiteLocalAddress || peer.isLoopbackAddress || peer.isLinkLocalAddress ||
            isTailscaleAddress(peer.hostAddress)
        if (!allowRemote && !isLocal) {
            socket.close()
            return
        }
        clients.add(socket)
        try {
            executor.execute {
                try { handleClient(socket) }
                catch (e: Exception) { if (running.get()) Log.d(TAG, "Request ended: ${e.javaClass.simpleName}") }
                finally { clients.remove(socket) }
            }
        } catch (_: RejectedExecutionException) {
            clients.remove(socket)
            socket.close()
        }
    }

    fun stop() {
        running.set(false)
        listener?.interrupt()
        runCatching { serverSocket?.close() }
        executor.shutdownNow()
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        // Keep persistent sessions intact across server restarts/reboots.
        // Sessions are only cleared on explicit /api/logout or credential change.
    }

    // Read headers from the same byte buffer as the body. A character reader can
    // prefetch (and lose) the first part of a binary upload or JSON login.
    private fun line(input: InputStream): String {
        val data = java.io.ByteArrayOutputStream()
        while (data.size() < 8192) {
            when (val byte = input.read()) {
                -1 -> throw java.io.EOFException()
                10 -> return data.toString("UTF-8").removeSuffix("\r")
                else -> data.write(byte)
            }
        }
        throw java.io.IOException("Header line too long")
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            val rawIn = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())


            val requestLine = line(rawIn)
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val fullPath = parts[1]
            val path = fullPath.substringBefore("?")
            val query = parseQuery(fullPath.substringAfter("?", ""))

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = line(rawIn)
                if (headers.size >= 80) return
                if (line.isEmpty()) break
                val idx = line.indexOf(":")
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] =
                        line.substring(idx + 1).trim()
                }
            }

            val hostHeader = headers["host"].orEmpty()
            val originHeader = headers["origin"]
            if (method == "POST" && originHeader != null && hostHeader.isNotEmpty() &&
                originHeader != "http://$hostHeader" && originHeader != "https://$hostHeader"
            ) {
                sendSimple(out, 403, "Forbidden", "text/plain", byteArrayOf())
                return
            }
            when {
                method == "GET" && path == "/api/health" ->
                    sendSimple(out, 200, "OK", "application/json", """{"service":"PocketNAS","ready":true}""".toByteArray())
                method == "GET" && (path == "/" || path == "/index.html") -> serveAsset("web/index.html", out)
                method == "GET" && !path.startsWith("/files/") && (path.endsWith(".png") || path.endsWith(".css") || path.endsWith(".js") || path.endsWith(".svg")) -> {
                    val assetName = path.removePrefix("/").substringAfterLast("/")
                    serveAsset("web/$assetName", out)
                }
                method == "POST" && path == "/api/login" -> {
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    handleLogin(s.inetAddress?.hostAddress ?: "unknown", contentLength, rawIn, out)
                }
                method == "POST" && path == "/api/logout" -> handleLogout(headers, out)
                path == "/api/profile" && method in listOf("GET", "POST") -> {
                    if (!requireAuth(headers, out)) return
                    val patch = if (method == "POST") {
                        val length = headers["content-length"]?.toIntOrNull() ?: 0
                        if (length !in 1..196608 || headers["content-type"]?.substringBefore(";") != "application/json") {
                            sendSimple(out, 400, "Bad Request", "application/json", "{}".toByteArray())
                            return
                        }
                        val bytes = ByteArray(length)
                        java.io.DataInputStream(rawIn).readFully(bytes)
                        String(bytes, Charsets.UTF_8)
                    } else null
                    val profile = synchronized(Profile) {
                        if (!isAuthorized(headers)) null
                        else try {
                            if (patch == null) Profile.snapshot(authPrefs)
                            else Profile.update(authPrefs, JSONObject(patch))
                        } catch (_: Exception) { JSONObject() }
                    }
                    when {
                        profile == null -> sendSimple(out, 401, "Unauthorized", "application/json", "{}".toByteArray())
                        profile.length() == 0 -> sendSimple(out, 400, "Bad Request", "application/json", "{}".toByteArray())
                        else -> sendSimple(out, 200, "OK", "application/json", profile.toString().toByteArray())
                    }
                }
                method == "GET" && path == "/api/status" -> {
                    if (!requireAuth(headers, out)) return
                    serveStatus(out)
                }
                method == "GET" && path == "/api/sync-window" -> {
                    if (!requireAuth(headers, out)) return
                    serveSyncWindow(out)
                }
                method == "GET" && path == "/api/files" -> {
                    if (!requireAuth(headers, out)) return
                    serveFileList(out)
                }
                method == "GET" && path == "/api/browse" -> {
                    if (!requireAuth(headers, out)) return
                    serveBrowse(query["path"] ?: "/", out)
                }
                method == "GET" && path == "/api/category" -> {
                    if (!requireAuth(headers, out)) return
                    serveCategory(query["type"] ?: "recent", out)
                }
                method == "GET" && path == "/api/apps" -> {
                    if (!requireAuth(headers, out)) return
                    serveInstalledApps(out)
                }
                method == "GET" && path == "/api/notifications" -> {
                    if (!requireAuth(headers, out)) return
                    sendSimple(
                        out, 200, "OK", "application/json",
                        NotificationBridgeService.getNotificationsJson().toByteArray()
                    )
                }
                method == "POST" && path == "/api/notifications/clear" -> {
                    if (!requireAuth(headers, out)) return
                    NotificationBridgeService.clear()
                    sendSimple(out, 200, "OK", "application/json", """{"ok":true}""".toByteArray())
                }
                method == "GET" && path.startsWith("/files/") -> {
                    if (!isAuthorized(headers)) {
                        sendSimple(out, 401, "Unauthorized", "text/plain", "Login required".toByteArray())
                        return
                    }
                    val rel = URLDecoder.decode(path.removePrefix("/files/"), "UTF-8")
                    serveFile(rel, headers["range"], out)
                }
                method == "POST" && path == "/api/upload" -> {
                    if (!requireAuth(headers, out)) return
                    val rawName = headers["x-file-name"] ?: "upload_${System.currentTimeMillis()}"
                    val fileName = File(URLDecoder.decode(rawName, "UTF-8")).name
                    val targetFolder = headers["x-target-folder-encoded"]?.let { URLDecoder.decode(it, "UTF-8") } ?: headers["x-target-folder"]?.takeIf { it.isNotBlank() } ?: "PocketNAS/Backups"
                    val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
                    handleUpload(targetFolder, fileName, contentLength, rawIn, out)
                }
                else -> sendSimple(out, 404, "Not Found", "text/plain", "Not found".toByteArray())
            }
        }
    }

    private fun requireAuth(headers: Map<String, String>, out: OutputStream): Boolean {
        if (!isAuthorized(headers)) {
            sendSimple(out, 401, "Unauthorized", "application/json", """{"error":"login_required"}""".toByteArray())
            return false
        }
        return true
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isEmpty()) return emptyMap()
        return qs.split("&").mapNotNull { pair ->
            val idx = pair.indexOf("=")
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun serveAsset(assetPath: String, out: OutputStream) {
        try {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            val mime = guessMime(assetPath)
            sendSimple(out, 200, "OK", mime, bytes)
        } catch (_: Exception) {
            sendSimple(out, 404, "Not Found", "text/plain", "Asset not found".toByteArray())
        }
    }

    private fun handleLogin(peerIp: String, contentLength: Int, input: InputStream, out: OutputStream) {
        if (isRateLimited(peerIp)) {
            sendSimple(out, 429, "Too Many Requests", "application/json", """{"ok":false,"error":"Too many attempts. Wait 1 minute."}""".toByteArray())
            return
        }
        if (contentLength !in 1..4096) {
            sendSimple(out, 400, "Bad Request", "application/json", "{}".toByteArray())
            return
        }
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < bodyBytes.size) {
            val read = input.read(bodyBytes, offset, bodyBytes.size - offset)
            if (read == -1) break
            offset += read
        }
        val body = String(bodyBytes, 0, offset, Charsets.UTF_8)
        val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
        val pin = json.optString("pin", "")
        val name = json.optString("name", "").trim()

        val token = synchronized(Profile) {
            if (name == getUsername() && pin == getAccessPin() && pin != "1234" && pin.isNotBlank())
                UUID.randomUUID().toString().also {
                    synchronized(sessions) { sessions.add(it) }
                    saveSessions()
                }
            else null
        }
        if (token != null) {
            clearFailedLogins(peerIp)
            val resp = JSONObject().put("ok", true).put("name", name).toString().toByteArray()
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/json\r\n")
                append("Set-Cookie: pocketnas_session=$token; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict\r\n")
                append("Content-Length: ${resp.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(resp)
            out.flush()
        } else {
            recordFailedLogin(peerIp)
            sendSimple(out, 401, "Unauthorized", "application/json", """{"ok":false,"error":"Wrong username or password"}""".toByteArray())
        }
    }

    private fun handleLogout(headers: Map<String, String>, out: OutputStream) {
        headers["cookie"]?.split(";")?.map { it.trim() }
            ?.firstOrNull { it.startsWith("pocketnas_session=") }
            ?.removePrefix("pocketnas_session=")
            ?.let {
                synchronized(sessions) { sessions.remove(it) }
                saveSessions()
            }
        val resp = """{"ok":true}""".toByteArray()
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/json\r\n")
            append("Set-Cookie: pocketnas_session=; Path=/; Max-Age=0; HttpOnly\r\n")
            append("Content-Length: ${resp.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(resp)
        out.flush()
    }

    /**
     * Returns true between 11:00 PM (23:00) and 2:00 AM (02:00) local time.
     * Used by clients to defer scheduled background backups to the quiet night window.
     */
    private fun isNightSyncWindow(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 23 || hour < 2
    }

    private fun serveSyncWindow(out: OutputStream) {
        val nightOnly = authPrefs.getBoolean(MainActivity.KEY_NIGHT_WINDOW_ONLY, true)
        val inWindow = isNightSyncWindow()
        val json = JSONObject().apply {
            put("nightWindowOnly", nightOnly)
            put("windowStart", "23:00")
            put("windowEnd", "02:00")
            put("inWindow", inWindow)
            put("allowBackgroundSync", !nightOnly || inWindow)
            put("onDemandMode", true)
        }
        sendSimple(out, 200, "OK", "application/json", json.toString().toByteArray())
    }

    private fun serveStatus(out: OutputStream) {
        val json = JSONObject().apply {
            put("totalBytes", storageRoot.totalSpace)
            put("freeBytes", storageRoot.usableSpace)
            put("root", storageRoot.absolutePath)
            put("port", port)
            put("profileVersion", Profile.version(authPrefs))
            put("storageAccess", MainActivity.storageGranted(context))
            put("autoStart", authPrefs.getBoolean(MainActivity.KEY_AUTO_START, true))
            put("allowRemote", authPrefs.getBoolean(MainActivity.KEY_ALLOW_REMOTE, true))
            put("batteryExempt", context.getSystemService(android.os.PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName))
            put("onDemandMode", true)
            put("nightWindowOnly", authPrefs.getBoolean(MainActivity.KEY_NIGHT_WINDOW_ONLY, true))
            put("inNightSyncWindow", isNightSyncWindow())
        }
        sendSimple(out, 200, "OK", "application/json", json.toString().toByteArray())
    }

    private fun serveFileList(out: OutputStream) {
        val result = JSONObject()
        listOf("Movies", "Backups").forEach { folderName ->
            val dir = File(appRoot, folderName)
            val arr = JSONArray()
            dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() }?.forEach { file ->
                arr.put(fileJson(file, "PocketNAS/$folderName/${file.name}"))
            }
            result.put(folderName.lowercase(), arr)
        }
        sendSimple(out, 200, "OK", "application/json", result.toString().toByteArray())
    }

    private fun serveBrowse(relPath: String, out: OutputStream) {
        val cleaned = relPath.trimStart('/')
        val target = File(storageRoot, cleaned).canonicalFile
        if (!target.toPath().startsWith(storageRoot.canonicalFile.toPath())) {
            sendSimple(out, 403, "Forbidden", "application/json", """{"error":"invalid_path"}""".toByteArray())
            return
        }
        if (!MainActivity.storageGranted(context)) {
            sendSimple(out, 403, "Forbidden", "application/json", """{"error":"storage_permission_required"}""".toByteArray())
            return
        }
        if (!target.exists() || !target.isDirectory) {
            sendSimple(out, 404, "Not Found", "application/json", """{"error":"folder_not_found"}""".toByteArray())
            return
        }
        val arr = JSONArray()
        target.listFiles()
            ?.filter { !it.name.startsWith(".") }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.forEach { f ->
                val rel = f.relativeTo(storageRoot).path.replace(File.separatorChar, '/')
                if (f.isDirectory) {
                    arr.put(JSONObject().apply {
                        put("name", f.name)
                        put("isDir", true)
                        put("path", "/$rel")
                    })
                } else {
                    arr.put(fileJson(f, rel))
                }
            }
        val resp = JSONObject().put("path", "/$cleaned").put("entries", arr)
        sendSimple(out, 200, "OK", "application/json", resp.toString().toByteArray())
    }

    private fun serveCategory(type: String, out: OutputStream) {
        if (!MainActivity.storageGranted(context)) {
            sendSimple(out, 403, "Forbidden", "application/json", """{"error":"storage_permission_required"}""".toByteArray())
            return
        }
        val results = mutableListOf<File>()
        val category = type.lowercase()
        val exts = when (category) {
            "images" -> setOf("jpg", "jpeg", "png", "webp", "gif", "heic")
            "videos" -> setOf("mp4", "mkv", "webm", "mov", "avi", "3gp")
            "audio" -> setOf("mp3", "m4a", "wav", "flac", "ogg", "aac")
            "docs", "documents" -> setOf("pdf", "doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv")
            else -> emptySet()
        }

        val roots = if (category == "downloads") {
            listOf(File(storageRoot, "Download"))
        } else {
            listOf(storageRoot)
        }

        for (root in roots) {
            if (!root.exists()) continue
            walkFiles(root, results, maxFiles = 300) { f ->
                if (category == "downloads" || category == "recent") true
                else f.extension.lowercase() in exts
            }
        }

        // Reading file metadata across Android's storage layer is expensive inside a comparator.
        val arr = JSONArray()
        results.map { it to it.lastModified() }.sortedByDescending { it.second }.take(200).forEach { (f, modified) ->
            val rel = f.relativeTo(storageRoot).path.replace(File.separatorChar, '/')
            arr.put(fileJson(f, rel, modified))
        }
        sendSimple(out, 200, "OK", "application/json", JSONObject().put("items", arr).toString().toByteArray())
    }

    private fun walkFiles(dir: File, out: MutableList<File>, maxFiles: Int, predicate: (File) -> Boolean) {
        if (out.size >= maxFiles) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (out.size >= maxFiles) return
            if (f.name.startsWith(".") || f.name == "Android") continue
            if (f.isDirectory) {
                walkFiles(f, out, maxFiles, predicate)
            } else if (f.isFile && predicate(f)) {
                out.add(f)
            }
        }
    }

    private fun serveInstalledApps(out: OutputStream) {
        val pm = context.packageManager
        val arr = JSONArray()
        val apps = pm.getInstalledApplications(0)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it to pm.getApplicationLabel(it).toString() }
            .sortedBy { it.second.lowercase() }

        for ((info, label) in apps) {
            val pkgInfo = try { pm.getPackageInfo(info.packageName, 0) } catch (_: Exception) { null }
            val apkSize = try { File(info.sourceDir).length() } catch (_: Exception) { 0L }
            arr.put(JSONObject().apply {
                put("name", label)
                put("pkg", info.packageName)
                put("version", pkgInfo?.versionName ?: "")
                put("size", apkSize)
            })
        }
        sendSimple(out, 200, "OK", "application/json", JSONObject().put("apps", arr).toString().toByteArray())
    }

    private fun fileJson(file: File, relPath: String, modified: Long = file.lastModified()): JSONObject {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
            .replace("+", "%20")
            .replace("%2F", "/")
        return JSONObject().apply {
            put("name", file.name)
            put("size", file.length())
            put("modified", modified)
            put("url", "/files/$encoded")
            put("mime", guessMime(file.name))
            put("isDir", false)
        }
    }

    private fun serveFile(relativePath: String, rangeHeader: String?, out: OutputStream) {
        val target = File(storageRoot, relativePath).canonicalFile
        if (!target.toPath().startsWith(storageRoot.canonicalFile.toPath()) || !target.exists() || !target.isFile) {
            sendSimple(out, 404, "Not Found", "text/plain", "File not found".toByteArray())
            return
        }

        val fileLen = target.length()
        val mime = guessMime(target.name)

        var start = 0L
        var end = fileLen - 1
        val isPartial = if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val range = rangeHeader.removePrefix("bytes=").split("-")
            start = if (range[0].isEmpty()) (fileLen - (range.getOrNull(1)?.toLongOrNull() ?: 0L)).coerceAtLeast(0)
                else range[0].toLongOrNull() ?: -1L
            end = if (range[0].isNotEmpty() && range.size > 1 && range[1].isNotEmpty()) range[1].toLongOrNull() ?: (fileLen - 1) else (fileLen - 1)
            if (end >= fileLen) end = fileLen - 1
            if (start < 0 || start > end || range.size != 2) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$fileLen\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            true
        } else {
            false
        }

        val contentLen = (end - start) + 1
        val header = buildString {
            if (isPartial) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $start-$end/$fileLen\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Security-Policy: sandbox\r\n")
            append("Cache-Control: private, no-store\r\n")
            if (!mime.startsWith("image/") && !mime.startsWith("video/") && !mime.startsWith("audio/") || mime == "image/svg+xml") {
                append("Content-Disposition: attachment\r\n")
            }
            append("Content-Type: $mime\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $contentLen\r\n")
            append("Connection: close\r\n\r\n")
        }

        out.write(header.toByteArray(Charsets.UTF_8))
        FileInputStream(target).use { fis ->
            if (start > 0) fis.skip(start)
            val buffer = ByteArray(64 * 1024)
            var remaining = contentLen
            while (remaining > 0) {
                val read = fis.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read == -1) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        out.flush()
    }

    private fun handleUpload(targetFolder: String, fileName: String, contentLength: Long, input: InputStream, out: OutputStream) {
        val dir = File(storageRoot, targetFolder.trimStart('/')).canonicalFile
        if (!dir.toPath().startsWith(storageRoot.canonicalFile.toPath())) {
            sendSimple(out, 403, "Forbidden", "application/json", """{"ok":false,"error":"invalid_path"}""".toByteArray())
            return
        }
        if (contentLength < 0 || fileName.isBlank() || fileName in listOf(".", "..")) {
            sendSimple(out, 400, "Bad Request", "application/json", "{}".toByteArray())
            return
        }
        dir.mkdirs()
        val dest = File(dir, fileName)
        if (dest.exists()) {
            sendSimple(out, 409, "Conflict", "application/json", """{"error":"file_exists"}""".toByteArray())
            return
        }
        if (contentLength > dir.usableSpace) {
            sendSimple(out, 507, "Insufficient Storage", "application/json", "{}".toByteArray())
            return
        }
        val temp = File.createTempFile(".pocketnas-", ".part", dir)
        try {
            FileOutputStream(temp).use { fos ->
                val buffer = ByteArray(64 * 1024)
                var remaining = contentLength
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read == -1) throw java.io.EOFException()
                    fos.write(buffer, 0, read)
                    remaining -= read
                }
            }
            synchronized(storageRoot) { Files.move(temp.toPath(), dest.toPath()) }
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            sendSimple(out, 409, "Conflict", "application/json", """{"error":"file_exists"}""".toByteArray())
            return
        } finally {
            temp.delete()
        }
        val resp = JSONObject().put("ok", true).put("name", fileName).toString()
        sendSimple(out, 200, "OK", "application/json", resp.toByteArray())
    }

    private fun sendSimple(
        out: OutputStream,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray
    ) {
        val header = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "svg" -> "image/svg+xml"
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
    }

    companion object {
        private const val TAG = "PocketNAS"
    }
}
