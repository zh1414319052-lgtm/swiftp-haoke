// SPDX-License-Identifier: GPL-3.0-or-later

package be.ppareit.swiftp.web

import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import be.ppareit.swiftp.App
import be.ppareit.swiftp.FsSettings
import be.ppareit.swiftp.MediaUpdater
import be.ppareit.swiftp.Util
import be.ppareit.swiftp.server.AuthResult
import be.ppareit.swiftp.server.UserPermission
import be.ppareit.swiftp.users.TempGuestStore
import be.ppareit.swiftp.users.UserStore
import be.ppareit.swiftp.utils.AllFilesVolumes
import be.ppareit.swiftp.utils.AllowedFolders
import be.ppareit.swiftp.utils.AppLanguageHelper
import be.ppareit.swiftp.utils.BandwidthLimiter
import be.ppareit.swiftp.utils.DeviceApprovalManager
import be.ppareit.swiftp.utils.FileUtil
import be.ppareit.swiftp.utils.IPSecurity
import be.ppareit.swiftp.utils.LanClipboardStore
import be.ppareit.swiftp.utils.PathFilter
import be.ppareit.swiftp.utils.TransferHistoryStore
import be.ppareit.swiftp.utils.TransferMonitor
import be.ppareit.swiftp.utils.TransferRecord
import be.ppareit.swiftp.utils.TrashManager
import com.google.gson.Gson
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Optional lightweight HTTP Companion Web File Manager + LAN Clipboard server.
 * Disabled by default; shares the exact same accounts, permissions, chroot confinement,
 * visibility filters, trash protection, rate limiting, and transfer history as FTP.
 */
class WebCompanionServer(private val port: Int) {

    private val gson = Gson()
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null

    private data class WebAuth(
        val username: String,
        val chroot: File,
        val permission: UserPermission,
        val guestId: String?,
    )

    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
    )

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            serverSocket = ss
            running = true
            pool = Executors.newFixedThreadPool(8) { r ->
                Thread(r, "SwiFTP-WebWorker").apply { isDaemon = true }
            }
            acceptThread = Thread({ acceptLoop(ss) }, "SwiFTP-WebAccept").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "Companion Web server listening on port $port")
            true
        } catch (e: IOException) {
            Log.e(TAG, "Failed to start companion Web server on port $port", e)
            stop()
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        pool?.shutdownNow()
        pool = null
        acceptThread = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            try {
                val client = ss.accept()
                pool?.execute { handleClient(client) }
            } catch (_: IOException) {
                if (!running) break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            val remoteIp = socket.inetAddress?.toString() ?: ""
            if (!IPSecurity.isIPValid(remoteIp)
                || !DeviceApprovalManager.checkIncomingClient(remoteIp, "HTTP")
            ) {
                sendText(socket.getOutputStream(), 403, "Forbidden", "text/plain", "Access denied")
                return
            }

            val input = BufferedInputStream(socket.getInputStream(), 16384)
            val output = BufferedOutputStream(socket.getOutputStream(), 16384)
            val req = parseRequest(input) ?: return

            if (req.method == "OPTIONS") {
                sendEmpty(output, 204, "No Content")
                return
            }

            val auth = authenticate(req)
            if (auth == null) {
                sendAuthRequired(output)
                return
            }

            when {
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") -> {
                    sendText(output, 200, "OK", "text/html; charset=utf-8", buildWebUiHtml())
                }
                req.method == "GET" && req.path == "/api/list" -> handleList(output, req, auth)
                req.method == "GET" && req.path == "/api/download" -> handleDownload(socket, output, req, auth, remoteIp)
                req.method == "GET" && req.path == "/api/zip" -> handleZip(socket, output, req, auth, remoteIp)
                req.method == "POST" && req.path == "/api/upload" -> handleUpload(socket, input, output, req, auth, remoteIp)
                req.method == "POST" && req.path == "/api/mkdir" -> handleMkdir(output, req, auth)
                req.method == "POST" && req.path == "/api/delete" -> handleDelete(output, req, auth)
                req.method == "POST" && req.path == "/api/rename" -> handleRename(output, req, auth)
                req.method == "GET" && req.path == "/api/clipboard" -> {
                    sendJson(output, 200, mapOf("items" to LanClipboardStore.listNotes()))
                }
                req.method == "POST" && req.path == "/api/clipboard" -> handleClipboardPost(input, output, req, auth, remoteIp)
                else -> sendText(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found")
            }
            output.flush()
        } catch (e: Exception) {
            Log.d(TAG, "Web request ended: ${e.message}")
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun parseRequest(input: BufferedInputStream): HttpRequest? {
        val requestLine = readAsciiLine(input) ?: return null
        val parts = requestLine.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val queryStr = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
        val query = LinkedHashMap<String, String>()
        if (queryStr.isNotEmpty()) {
            for (pair in queryStr.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = urlDecode(pair.substring(0, eq))
                    val v = urlDecode(pair.substring(eq + 1))
                    query[k] = v
                }
            }
        }
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                    line.substring(colon + 1).trim()
            }
        }
        return HttpRequest(method, path, query, headers)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16_384) return null
            b = input.read()
        }
        return baos.toString("UTF-8")
    }

    private fun authenticate(req: HttpRequest): WebAuth? {
        val authHeader = req.headers["authorization"]
        if (authHeader != null && authHeader.startsWith("Basic ", ignoreCase = true)) {
            val decoded = try {
                String(Base64.decode(authHeader.substring(6).trim(), Base64.DEFAULT), StandardCharsets.UTF_8)
            } catch (_: Exception) {
                return null
            }
            val sep = decoded.indexOf(':')
            if (sep < 0) return null
            val user = decoded.substring(0, sep)
            val pass = decoded.substring(sep + 1)
            if (user == "anonymous" && FsSettings.allowAnonymous()) {
                val anonChroot = FsSettings.getAnonChroot().ifEmpty { FsSettings.getDefaultChrootDir().path }
                return WebAuth("anonymous", File(anonChroot), UserPermission.READ_ONLY, null)
            }
            val res = UserStore.authenticate(user, pass)
            if (res is AuthResult.Accepted) {
                return WebAuth(user, File(res.chroot), res.permission, res.guestId)
            }
            return null
        }
        if (FsSettings.allowAnonymous() && !UserStore.users().any { it.enabled }) {
            val anonChroot = FsSettings.getAnonChroot().ifEmpty { FsSettings.getDefaultChrootDir().path }
            return WebAuth("anonymous", File(anonChroot), UserPermission.READ_ONLY, null)
        }
        return null
    }

    private fun resolveSafeFile(chroot: File, relPath: String): File? {
        val clean = relPath.replace('\\', '/').trimStart('/')
        if (Util.useScopedStorage()) {
            val target = if (clean.isEmpty()) chroot else File(chroot, clean)
            val canonical = try { target.canonicalFile } catch (_: IOException) { return null }
            val chrootCanon = try { chroot.canonicalPath } catch (_: IOException) { return null }
            if (canonical.path != chrootCanon && !canonical.path.startsWith("$chrootCanon/")) return null
            val mapped = File(AllowedFolders.physicalPathForVirtual(canonical.path) ?: canonical.path)
            if (PathFilter.isPathHidden(mapped)) return null
            return mapped
        }
        if (AllFilesVolumes.servesVirtualRoot(chroot)) {
            val target = if (clean.isEmpty()) chroot else File(chroot, clean)
            val canonical = try { target.canonicalPath } catch (_: IOException) { return null }
            if (AllFilesVolumes.isVirtualRoot(canonical)) return File(canonical)
            val physical = AllFilesVolumes.physicalPathForVirtual(canonical) ?: return null
            val mapped = File(physical)
            if (PathFilter.isPathHidden(mapped)) return null
            return mapped
        }
        val target = if (clean.isEmpty()) chroot else File(chroot, clean)
        val chrootCanon = try { chroot.canonicalPath } catch (_: IOException) { return null }
        val targetCanon = try { target.canonicalFile } catch (_: IOException) { return null }
        if (targetCanon.path != chrootCanon && !targetCanon.path.startsWith("$chrootCanon/")) {
            return null
        }
        if (PathFilter.isPathHidden(targetCanon)) return null
        return targetCanon
    }

    private fun handleList(output: OutputStream, req: HttpRequest, auth: WebAuth) {
        val rel = normalizeRelPath(req.query["path"] ?: "/")
        val dir = resolveSafeFile(auth.chroot, rel)
        if (dir == null) {
            sendJson(output, 403, mapOf("error" to "Access denied"))
            return
        }
        val items = mutableListOf<Map<String, Any>>()
        if (!Util.useScopedStorage() && AllFilesVolumes.isVirtualRoot(dir.path)) {
            for (vol in AllFilesVolumes.available()) {
                val f = File(vol.path)
                items.add(
                    mapOf(
                        "name" to vol.name,
                        "path" to "/${vol.name}",
                        "isDir" to true,
                        "size" to 0L,
                        "mtime" to f.lastModified(),
                        "mime" to "",
                    )
                )
            }
        } else if (Util.useScopedStorage()) {
            if (AllowedFolders.isVirtual(dir.path)) {
                for (name in AllowedFolders.childNamesUnder(dir.path)) {
                    if (PathFilter.isHiddenName(name)) continue
                    val childRel = joinRel(rel, name)
                    items.add(mapOf("name" to name, "path" to childRel, "isDir" to true, "size" to 0L, "mtime" to 0L, "mime" to ""))
                }
            } else {
                val doc = AllowedFolders.documentAt(dir.path)
                if (doc == null || !doc.isDirectory) {
                    sendJson(output, 404, mapOf("error" to "Directory not found"))
                    return
                }
                for (child in doc.listFiles()) {
                    val name = child.name ?: continue
                    if (PathFilter.isHiddenName(name)) continue
                    items.add(
                        mapOf(
                            "name" to name,
                            "path" to joinRel(rel, name),
                            "isDir" to child.isDirectory,
                            "size" to if (child.isDirectory) 0L else child.length(),
                            "mtime" to child.lastModified(),
                            "mime" to (child.type ?: guessMime(name)),
                        )
                    )
                }
            }
        } else {
            if (!dir.exists() || !dir.isDirectory) {
                sendJson(output, 404, mapOf("error" to "Directory not found"))
                return
            }
            val children = dir.listFiles() ?: emptyArray()
            for (child in children) {
                if (PathFilter.isHiddenName(child.name)) continue
                items.add(
                    mapOf(
                        "name" to child.name,
                        "path" to joinRel(rel, child.name),
                        "isDir" to child.isDirectory,
                        "size" to if (child.isDirectory) 0L else child.length(),
                        "mtime" to child.lastModified(),
                        "mime" to if (child.isDirectory) "" else guessMime(child.name),
                    )
                )
            }
        }
        items.sortWith(compareByDescending<Map<String, Any>> { it["isDir"] as Boolean }
            .thenBy { (it["name"] as String).lowercase(Locale.ROOT) })

        sendJson(
            output,
            200,
            mapOf(
                "path" to rel,
                "user" to auth.username,
                "permission" to auth.permission.id,
                "canRead" to auth.permission.canRead(),
                "canWrite" to auth.permission.canWrite(),
                "canDelete" to auth.permission.canDeleteOrRename(),
                "items" to items,
            ),
        )
    }

    private fun handleDownload(
        socket: Socket,
        output: OutputStream,
        req: HttpRequest,
        auth: WebAuth,
        remoteIp: String,
    ) {
        if (!auth.permission.canRead()) {
            sendText(output, 403, "Forbidden", "text/plain; charset=utf-8", "Upload-only account cannot download")
            return
        }
        val rel = normalizeRelPath(req.query["path"] ?: "")
        val target = resolveSafeFile(auth.chroot, rel)
        if (target == null) {
            sendText(output, 403, "Forbidden", "text/plain", "Access denied")
            return
        }
        val doc: DocumentFile? = if (Util.useScopedStorage()) AllowedFolders.documentAt(target.path) else null
        val exists = if (doc != null) doc.exists() && doc.isFile else (target.exists() && target.isFile)
        if (!exists) {
            sendText(output, 404, "Not Found", "text/plain", "File not found")
            return
        }
        val fileLen = doc?.length() ?: target.length()
        val fileName = doc?.name ?: target.name
        val mime = doc?.type ?: guessMime(fileName)
        val inline = req.query["inline"] == "1" && isSafeInlinePreviewMime(mime)

        var startOffset = 0L
        var endOffset = (fileLen - 1L).coerceAtLeast(0L)
        var partial = false
        val rangeHeader = req.headers["range"]
        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && fileLen > 0) {
            val rangeSpec = rangeHeader.substring(6).split(',')[0].trim()
            val dash = rangeSpec.indexOf('-')
            if (dash >= 0) {
                val s = rangeSpec.substring(0, dash).trim().toLongOrNull()
                val e = rangeSpec.substring(dash + 1).trim().toLongOrNull()
                if (s != null && s in 0 until fileLen) {
                    startOffset = s
                    endOffset = if (e != null && e >= s) e.coerceAtMost(fileLen - 1L) else fileLen - 1L
                    partial = true
                }
            }
        }
        val contentLength = if (fileLen == 0L) 0L else (endOffset - startOffset + 1L)
        val disp = if (inline) "inline" else "attachment; filename*=UTF-8''${urlEncodeSegment(fileName)}"

        val headerBuf = StringBuilder()
        if (partial) {
            headerBuf.append("HTTP/1.1 206 Partial Content\r\n")
            headerBuf.append("Content-Range: bytes $startOffset-$endOffset/$fileLen\r\n")
        } else {
            headerBuf.append("HTTP/1.1 200 OK\r\n")
        }
        headerBuf.append("Content-Type: $mime\r\n")
        headerBuf.append("Content-Length: $contentLength\r\n")
        headerBuf.append("Content-Disposition: $disp\r\n")
        headerBuf.append("X-Content-Type-Options: nosniff\r\n")
        headerBuf.append("Content-Security-Policy: sandbox\r\n")
        headerBuf.append("Accept-Ranges: bytes\r\n")
        headerBuf.append("Connection: close\r\n\r\n")
        output.write(headerBuf.toString().toByteArray(StandardCharsets.UTF_8))

        val sessionId = TransferMonitor.registerWebSession(remoteIp, auth.username) {
            try { socket.close() } catch (_: IOException) {}
        }
        TransferMonitor.setSessionTransfer(sessionId, fileName, TransferRecord.DIR_DOWNLOAD)
        val startMs = System.currentTimeMillis()
        var sent = 0L
        val limiter = BandwidthLimiter()
        try {
            val stream: InputStream? = if (doc != null) {
                App.getAppContext().contentResolver.openInputStream(doc.uri)
            } else {
                FileInputStream(target)
            }
            stream?.use { ins ->
                if (startOffset > 0) {
                    var rem = startOffset
                    while (rem > 0) {
                        val sk = ins.skip(rem)
                        if (sk > 0) rem -= sk else if (ins.read() == -1) break else rem--
                    }
                }
                val buf = ByteArray(65536)
                var remaining = contentLength
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = ins.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                    sent += n
                    TransferMonitor.reportDownloadBytes(sessionId, n.toLong())
                    limiter.throttle(n.toLong())
                }
            }
            if (!inline) {
                TransferHistoryStore.record(
                    TransferRecord.DIR_DOWNLOAD,
                    "WEB",
                    fileName,
                    target.absolutePath,
                    sent,
                    System.currentTimeMillis() - startMs,
                    remoteIp,
                    auth.username,
                )
                TempGuestStore.recordTransfer(auth.guestId)
            }
        } finally {
            TransferMonitor.setSessionTransfer(sessionId, "", "")
            TransferMonitor.unregisterSession(sessionId)
        }
    }

    private fun handleZip(
        socket: Socket,
        output: OutputStream,
        req: HttpRequest,
        auth: WebAuth,
        remoteIp: String,
    ) {
        if (!auth.permission.canRead()) {
            sendText(output, 403, "Forbidden", "text/plain; charset=utf-8", "Upload-only account cannot download")
            return
        }
        val rel = normalizeRelPath(req.query["path"] ?: "/")
        val dir = resolveSafeFile(auth.chroot, rel)
        if (dir == null || Util.useScopedStorage() || !dir.exists() || !dir.isDirectory) {
            sendText(output, 400, "Bad Request", "text/plain; charset=utf-8", "Folder ZIP download requires full storage access on an existing folder.")
            return
        }
        val zipName = (dir.name.ifEmpty { "archive" }) + ".zip"
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/zip\r\n" +
            "Content-Disposition: attachment; filename*=UTF-8''${urlEncodeSegment(zipName)}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.UTF_8))

        val sessionId = TransferMonitor.registerWebSession(remoteIp, auth.username) {
            try { socket.close() } catch (_: IOException) {}
        }
        TransferMonitor.setSessionTransfer(sessionId, zipName, TransferRecord.DIR_DOWNLOAD)
        val limiter = BandwidthLimiter()
        val startMs = System.currentTimeMillis()
        var totalBytes = 0L
        try {
            val zos = ZipOutputStream(output)
            val counter = IntArray(1)
            fun addDir(current: File, prefix: String, depth: Int) {
                if (depth > 16 || counter[0] > 5000) return
                val children = current.listFiles() ?: return
                val buf = ByteArray(65536)
                for (child in children) {
                    if (PathFilter.isHiddenName(child.name)) continue
                    val entryName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                    if (child.isDirectory) {
                        addDir(child, entryName, depth + 1)
                    } else if (child.isFile && child.canRead()) {
                        counter[0]++
                        if (counter[0] > 5000) return
                        zos.putNextEntry(ZipEntry(entryName))
                        FileInputStream(child).use { fis ->
                            while (true) {
                                val n = fis.read(buf)
                                if (n <= 0) break
                                zos.write(buf, 0, n)
                                totalBytes += n
                                TransferMonitor.reportDownloadBytes(sessionId, n.toLong())
                                limiter.throttle(n.toLong())
                            }
                        }
                        zos.closeEntry()
                    }
                }
            }
            addDir(dir, "", 0)
            zos.finish()
            zos.flush()
            TransferHistoryStore.record(
                TransferRecord.DIR_DOWNLOAD,
                "WEB",
                zipName,
                dir.absolutePath,
                totalBytes,
                System.currentTimeMillis() - startMs,
                remoteIp,
                auth.username,
            )
            TempGuestStore.recordTransfer(auth.guestId)
        } finally {
            TransferMonitor.setSessionTransfer(sessionId, "", "")
            TransferMonitor.unregisterSession(sessionId)
        }
    }

    private fun handleUpload(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        req: HttpRequest,
        auth: WebAuth,
        remoteIp: String,
    ) {
        if (!auth.permission.canWrite()) {
            sendJson(output, 403, mapOf("error" to "Read-only account"))
            return
        }
        val dirRel = normalizeRelPath(req.query["dir"] ?: "/")
        val rawName = (req.query["name"] ?: "").trim()
        val safeName = rawName.substringAfterLast('/').substringAfterLast('\\')
        if (safeName.isEmpty() || safeName == "." || safeName == ".." || PathFilter.isHiddenName(safeName)) {
            sendJson(output, 400, mapOf("error" to "Invalid file name"))
            return
        }
        val contentLength = req.headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength < 0L) {
            sendJson(output, 411, mapOf("error" to "Content-Length required"))
            return
        }
        val targetDir = resolveSafeFile(auth.chroot, dirRel)
        if (targetDir == null) {
            sendJson(output, 403, mapOf("error" to "Access denied"))
            return
        }
        val targetFile = File(targetDir, safeName)
        val sessionId = TransferMonitor.registerWebSession(remoteIp, auth.username) {
            try { socket.close() } catch (_: IOException) {}
        }
        TransferMonitor.setSessionTransfer(sessionId, safeName, TransferRecord.DIR_UPLOAD)
        val limiter = BandwidthLimiter()
        val startMs = System.currentTimeMillis()
        var written = 0L
        var createdDoc: DocumentFile? = null
        try {
            val outStream: OutputStream = if (Util.useScopedStorage()) {
                val doc = FileUtil.mkfile(targetFile, guessMime(safeName))
                    ?: throw IOException("Cannot create SAF document")
                createdDoc = doc
                App.getAppContext().contentResolver.openOutputStream(doc.uri, "wt")
                    ?: throw IOException("Cannot open SAF stream")
            } else {
                targetFile.parentFile?.mkdirs()
                FileOutputStream(targetFile)
            }
            outStream.use { os ->
                val buf = ByteArray(65536)
                var rem = contentLength
                while (rem > 0) {
                    val toRead = minOf(buf.size.toLong(), rem).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) throw IOException("Unexpected end of upload stream")
                    os.write(buf, 0, n)
                    rem -= n
                    written += n
                    TransferMonitor.reportUploadBytes(sessionId, n.toLong())
                    limiter.throttle(n.toLong())
                }
            }
            MediaUpdater.notifyFileCreated(targetFile.absolutePath)
            TransferHistoryStore.record(
                TransferRecord.DIR_UPLOAD,
                "WEB",
                safeName,
                targetFile.absolutePath,
                written,
                System.currentTimeMillis() - startMs,
                remoteIp,
                auth.username,
            )
            TempGuestStore.recordTransfer(auth.guestId)
            sendJson(output, 200, mapOf("ok" to true, "bytes" to written))
        } catch (e: Exception) {
            if (written == 0L) {
                createdDoc?.delete()
                if (!Util.useScopedStorage() && targetFile.exists() && targetFile.length() == 0L) {
                    targetFile.delete()
                }
            }
            sendJson(output, 500, mapOf("error" to (e.message ?: "Upload failed")))
        } finally {
            TransferMonitor.setSessionTransfer(sessionId, "", "")
            TransferMonitor.unregisterSession(sessionId)
        }
    }

    private fun handleMkdir(output: OutputStream, req: HttpRequest, auth: WebAuth) {
        if (!auth.permission.canWrite()) {
            sendJson(output, 403, mapOf("error" to "Read-only account"))
            return
        }
        val rel = normalizeRelPath(req.query["path"] ?: "")
        val dir = resolveSafeFile(auth.chroot, rel)
        if (dir == null) {
            sendJson(output, 403, mapOf("error" to "Access denied"))
            return
        }
        val ok = FileUtil.mkdir(dir)
        sendJson(output, if (ok) 200 else 400, mapOf("ok" to ok))
    }

    private fun handleDelete(output: OutputStream, req: HttpRequest, auth: WebAuth) {
        if (!auth.permission.canDeleteOrRename()) {
            sendJson(output, 403, mapOf("error" to "Delete not permitted for this account"))
            return
        }
        val rel = normalizeRelPath(req.query["path"] ?: "")
        if (rel == "/") {
            sendJson(output, 400, mapOf("error" to "Cannot delete root"))
            return
        }
        val target = resolveSafeFile(auth.chroot, rel)
        if (target == null) {
            sendJson(output, 403, mapOf("error" to "Access denied"))
            return
        }
        val ok = if (Util.useScopedStorage()) {
            AllowedFolders.documentAt(target.path)?.delete() ?: false
        } else {
            TrashManager.moveToTrash(target) || FileUtil.deleteFile(target)
        }
        sendJson(output, if (ok) 200 else 400, mapOf("ok" to ok))
    }

    private fun handleRename(output: OutputStream, req: HttpRequest, auth: WebAuth) {
        if (!auth.permission.canDeleteOrRename()) {
            sendJson(output, 403, mapOf("error" to "Rename not permitted for this account"))
            return
        }
        val fromRel = normalizeRelPath(req.query["from"] ?: "")
        val newName = (req.query["name"] ?: "").trim()
        if (newName.isEmpty() || newName.contains('/') || newName.contains('\\') || newName == "." || newName == "..") {
            sendJson(output, 400, mapOf("error" to "Invalid name"))
            return
        }
        val src = resolveSafeFile(auth.chroot, fromRel)
        val parent = src?.parentFile
        if (src == null || parent == null) {
            sendJson(output, 403, mapOf("error" to "Access denied"))
            return
        }
        val dst = File(parent, newName)
        val ok = if (Util.useScopedStorage()) {
            AllowedFolders.documentAt(src.path)?.renameTo(newName) ?: false
        } else {
            src.renameTo(dst)
        }
        sendJson(output, if (ok) 200 else 400, mapOf("ok" to ok))
    }

    private fun handleClipboardPost(
        input: InputStream,
        output: OutputStream,
        req: HttpRequest,
        auth: WebAuth,
        remoteIp: String,
    ) {
        if (!auth.permission.canWrite()) {
            sendJson(output, 403, mapOf("error" to "Read-only account cannot post notes"))
            return
        }
        val len = (req.headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 32_768)
        val bodyBytes = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val n = input.read(bodyBytes, offset, len - offset)
            if (n <= 0) break
            offset += n
        }
        val text = String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
        val sender = remoteIp.removePrefix("/").ifBlank { "Web" }
        val note = LanClipboardStore.addNote(text, sender)
        if (note == null) {
            sendJson(output, 400, mapOf("error" to "Empty text"))
        } else {
            sendJson(output, 200, mapOf("ok" to true, "note" to note))
        }
    }

    private fun normalizeRelPath(path: String): String {
        val clean = "/" + path.replace('\\', '/').trim('/')
        return clean.replace(Regex("/+"), "/")
    }

    private fun joinRel(dir: String, name: String): String =
        if (dir == "/") "/$name" else "$dir/$name"

    private fun urlDecode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }

    private fun urlEncodeSegment(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(StandardCharsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code)
                || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            ) {
                sb.append(c.toChar())
            } else {
                sb.append(String.format(Locale.US, "%%%02X", c))
            }
        }
        return sb.toString()
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun isSafeInlinePreviewMime(mime: String): Boolean {
        val low = mime.lowercase(Locale.ROOT).substringBefore(';').trim()
        if (low == "image/svg+xml" || low == "text/html" || low == "application/xhtml+xml") return false
        return low.startsWith("image/") || low.startsWith("video/") || low.startsWith("audio/")
            || low == "text/plain" || low == "application/pdf"
    }

    private fun sendAuthRequired(output: OutputStream) {
        val body = "Authentication required".toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 401 Unauthorized\r\n" +
            "WWW-Authenticate: Basic realm=\"SwiFTP\"\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        output.write(body)
    }

    private fun sendEmpty(output: OutputStream, code: Int, status: String) {
        output.write("HTTP/1.1 $code $status\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendJson(output: OutputStream, code: Int, payload: Any) {
        val json = gson.toJson(payload)
        val status = if (code == 200) "OK" else "Error"
        sendText(output, code, status, "application/json; charset=utf-8", json)
    }

    private fun sendText(output: OutputStream, code: Int, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        output.write(bytes)
    }

    private fun buildWebUiHtml(): String {
        val zh = AppLanguageHelper.isChinesePrimary()
        val title = if (zh) "文件传输协议服务器 · 网页伴随端" else "FTP Server · Web Companion"
        val tabFiles = if (zh) "文件管理" else "Files"
        val tabClip = if (zh) "局域网剪贴板" else "LAN Clipboard"
        val uploadLabel = if (zh) "上传文件（支持拖拽）" else "Upload files (or drag & drop)"
        val mkdirLabel = if (zh) "新建文件夹" else "New folder"
        val zipLabel = if (zh) "打包下载当前目录" else "Download folder ZIP"
        val refreshLabel = if (zh) "刷新" else "Refresh"
        val sendClipLabel = if (zh) "发送到手机" else "Send to phone"
        val clipPlaceholder = if (zh) "输入文字、链接或验证码，手机端实时可见…" else "Type text or links to share with the phone..."
        return """<!doctype html>
<html lang="${if (zh) "zh-CN" else "en"}"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title>
<style>
:root{--bg:#f4f7f8;--card:#fff;--fg:#182026;--muted:#5c7080;--pri:#268397;--border:#dce4e8;--danger:#c62828}
@media(prefers-color-scheme:dark){:root{--bg:#12171a;--card:#1b2328;--fg:#e8eef2;--muted:#9aa9b4;--pri:#4db6ac;--border:#2b3840;--danger:#ef5350}}
*{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg)}
header{background:var(--pri);color:#fff;padding:14px 18px;display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px}
header h1{margin:0;font-size:18px}
.tabs{display:flex;gap:8px}.tabs button{background:rgba(255,255,255,.18);border:0;color:#fff;padding:7px 14px;border-radius:18px;cursor:pointer;font-weight:600}
.tabs button.active{background:#fff;color:#182026}
main{max-width:980px;margin:16px auto;padding:0 12px}
.card{background:var(--card);border:1px solid var(--border);border-radius:12px;padding:14px;margin-bottom:14px}
.toolbar{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-bottom:10px}
.btn{background:var(--pri);color:#fff;border:0;border-radius:8px;padding:8px 12px;cursor:pointer;font-size:13px;text-decoration:none;display:inline-flex;align-items:center}
.btn.sec{background:transparent;color:var(--fg);border:1px solid var(--border)}
.btn.del{background:transparent;color:var(--danger);border:1px solid var(--border);padding:4px 8px;font-size:12px}
.crumbs{font-size:13px;color:var(--muted);margin-bottom:8px;word-break:break-all}
.crumbs a{color:var(--pri);text-decoration:none;cursor:pointer}
.drop{border:2px dashed var(--border);border-radius:10px;padding:14px;text-align:center;color:var(--muted);margin-bottom:10px;transition:.15s}
.drop.over{border-color:var(--pri);background:rgba(38,131,151,.08);color:var(--fg)}
table{width:100%;border-collapse:collapse;font-size:14px}
th,td{padding:9px 6px;border-bottom:1px solid var(--border);text-align:left}
td.act{white-space:nowrap;text-align:right}
a.item{color:var(--fg);text-decoration:none;font-weight:500;cursor:pointer}
a.item:hover{color:var(--pri)}
textarea{width:100%;min-height:90px;padding:10px;border:1px solid var(--border);border-radius:8px;background:var(--bg);color:var(--fg);font-size:14px}
.note{border:1px solid var(--border);border-radius:8px;padding:10px;margin-top:8px;white-space:pre-wrap;word-break:break-word}
.meta{font-size:12px;color:var(--muted);margin-bottom:4px;display:flex;justify-content:space-between}
#status{font-size:13px;color:var(--pri);min-height:18px;margin-bottom:6px}
.hidden{display:none}
#modal{position:fixed;inset:0;background:rgba(0,0,0,.7);display:none;align-items:center;justify-content:center;padding:16px;z-index:20}
#modal .box{background:var(--card);max-width:90vw;max-height:90vh;border-radius:12px;padding:12px;overflow:auto}
#modal img,#modal video{max-width:82vw;max-height:74vh;display:block}
</style></head><body>
<header><h1>$title</h1>
<div class="tabs"><button id="tFiles" class="active" onclick="showTab('files')">$tabFiles</button>
<button id="tClip" onclick="showTab('clip')">$tabClip</button></div></header>
<main>
<section id="pFiles" class="card">
<div class="crumbs" id="crumbs"></div>
<div class="toolbar">
<label class="btn">$uploadLabel<input id="fileIn" type="file" multiple class="hidden"></label>
<button id="bMkdir" class="btn sec" onclick="mkdirPrompt()">$mkdirLabel</button>
<a id="bZip" class="btn sec" href="/api/zip?path=/">$zipLabel</a>
<button class="btn sec" onclick="loadDir(curPath)">$refreshLabel</button>
</div>
<div id="drop" class="drop">$uploadLabel</div>
<div id="status"></div>
<table><tbody id="rows"></tbody></table>
</section>
<section id="pClip" class="card hidden">
<textarea id="clipIn" placeholder="$clipPlaceholder"></textarea>
<div style="margin-top:8px;display:flex;gap:8px"><button class="btn" onclick="sendClip()">$sendClipLabel</button>
<button class="btn sec" onclick="loadClip()">$refreshLabel</button></div>
<div id="clipList"></div>
</section>
</main>
<div id="modal" onclick="if(event.target===this)this.style.display='none'"><div class="box" id="modalBox"></div></div>
<script>
const ZH=${if (zh) "true" else "false"};
let curPath='/', canRead=false, canWrite=false, canDelete=false;
function fmtSize(b){if(b<1024)return b+' B';if(b<1048576)return(b/1024).toFixed(1)+' KB';if(b<1073741824)return(b/1048576).toFixed(2)+' MB';return(b/1073741824).toFixed(2)+' GB';}
function showTab(t){
 document.getElementById('pFiles').classList.toggle('hidden',t!=='files');
 document.getElementById('pClip').classList.toggle('hidden',t!=='clip');
 document.getElementById('tFiles').classList.toggle('active',t==='files');
 document.getElementById('tClip').classList.toggle('active',t==='clip');
 if(t==='clip')loadClip();
}
async function loadDir(p){
 curPath=p||'/';
 const r=await fetch('/api/list?path='+encodeURIComponent(curPath));
 const d=await r.json();
 if(!r.ok){document.getElementById('status').textContent=d.error||'Error';return;}
 canRead=!!d.canRead; canWrite=!!d.canWrite; canDelete=!!d.canDelete;
 document.getElementById('bMkdir').style.display=canWrite?'':'none';
 document.getElementById('drop').style.display=canWrite?'':'none';
 document.getElementById('bZip').style.display=canRead?'':'none';
 document.getElementById('bZip').href='/api/zip?path='+encodeURIComponent(curPath);
 renderCrumbs(curPath);
 const tb=document.getElementById('rows'); tb.innerHTML='';
 if(curPath!=='/'){
  const parent=curPath.substring(0,curPath.lastIndexOf('/'))||'/';
  const ptr=document.createElement('tr');
  const ptd=document.createElement('td'); ptd.colSpan=3;
  const pa=document.createElement('a'); pa.className='item'; pa.textContent='📁 ..';
  pa.onclick=()=>loadDir(parent);
  ptd.appendChild(pa); ptr.appendChild(ptd); tb.appendChild(ptr);
 }
 for(const it of d.items){
  const tr=document.createElement('tr');
  const icon=it.isDir?'📁':'📄';
  const td1=document.createElement('td');
  const a=document.createElement('a'); a.className='item'; a.textContent=icon+' '+it.name;
  a.onclick=()=>{if(it.isDir)loadDir(it.path);else if(canRead)previewOrDownload(it);};
  td1.appendChild(a);
  const td2=document.createElement('td'); td2.style.color='var(--muted)'; td2.textContent=it.isDir?'':fmtSize(it.size);
  const td3=document.createElement('td'); td3.className='act';
  if(!it.isDir && canRead){
   const dl=document.createElement('a'); dl.className='btn sec'; dl.style.padding='4px 8px'; dl.style.fontSize='12px';
   dl.href='/api/download?path='+encodeURIComponent(it.path); dl.textContent=ZH?'下载':'Download';
   td3.appendChild(dl);
  }
  if(canDelete){
   const rn=document.createElement('button'); rn.className='btn sec'; rn.style.marginLeft='4px'; rn.style.padding='4px 8px'; rn.style.fontSize='12px';
   rn.textContent=ZH?'重命名':'Rename'; rn.onclick=()=>renameItem(it); td3.appendChild(rn);
   const rm=document.createElement('button'); rm.className='btn del'; rm.style.marginLeft='4px';
   rm.textContent=ZH?'删除':'Delete'; rm.onclick=()=>deleteItem(it); td3.appendChild(rm);
  }
  tr.append(td1,td2,td3); tb.appendChild(tr);
 }
}
function renderCrumbs(p){
 const parts=p.split('/').filter(Boolean); let acc='';
 const el=document.getElementById('crumbs'); el.innerHTML='';
 const rootA=document.createElement('a'); rootA.textContent='/'; rootA.onclick=()=>loadDir('/'); el.appendChild(rootA);
 for(const seg of parts){
  acc+='/'+seg; const target=acc;
  el.appendChild(document.createTextNode(' / '));
  const a=document.createElement('a'); a.textContent=seg; a.onclick=()=>loadDir(target); el.appendChild(a);
 }
}
function previewOrDownload(it){
 const url='/api/download?inline=1&path='+encodeURIComponent(it.path);
 const box=document.getElementById('modalBox'); box.innerHTML='';
 if((it.mime||'').startsWith('image/')){
  const img=document.createElement('img'); img.src=url; box.appendChild(img);
  document.getElementById('modal').style.display='flex';
 }else if((it.mime||'').startsWith('video/')){
  const v=document.createElement('video'); v.src=url; v.controls=true; box.appendChild(v);
  document.getElementById('modal').style.display='flex';
 }else{ window.location='/api/download?path='+encodeURIComponent(it.path); }
}
async function uploadFiles(files){
 if(!canWrite||!files||!files.length)return;
 const st=document.getElementById('status');
 for(let i=0;i<files.length;i++){
  const f=files[i];
  st.textContent=(ZH?'正在上传 ':'Uploading ')+(i+1)+'/'+files.length+': '+f.name+'...';
  const r=await fetch('/api/upload?dir='+encodeURIComponent(curPath)+'&name='+encodeURIComponent(f.name),{method:'POST',body:f});
  if(!r.ok){st.textContent=(ZH?'上传失败: ':'Failed: ')+f.name;return;}
 }
 st.textContent=ZH?'上传完成':'Upload complete';
 loadDir(curPath);
}
async function mkdirPrompt(){
 const n=prompt(ZH?'请输入新文件夹名称：':'New folder name:'); if(!n)return;
 const p=(curPath==='/'?'':curPath)+'/'+n.trim();
 await fetch('/api/mkdir?path='+encodeURIComponent(p),{method:'POST'}); loadDir(curPath);
}
async function deleteItem(it){
 if(!confirm((ZH?'确定删除 ':'Delete ')+it.name+'?'))return;
 await fetch('/api/delete?path='+encodeURIComponent(it.path),{method:'POST'}); loadDir(curPath);
}
async function renameItem(it){
 const n=prompt(ZH?'新名称：':'New name:',it.name); if(!n||n===it.name)return;
 await fetch('/api/rename?from='+encodeURIComponent(it.path)+'&name='+encodeURIComponent(n),{method:'POST'}); loadDir(curPath);
}
async function loadClip(){
 const r=await fetch('/api/clipboard'); const d=await r.json();
 const list=document.getElementById('clipList'); list.innerHTML='';
 for(const n of (d.items||[])){
  const div=document.createElement('div'); div.className='note';
  const m=document.createElement('div'); m.className='meta';
  m.textContent=n.sender+' · '+new Date(n.timestampMs).toLocaleString();
  const body=document.createElement('div'); body.textContent=n.text;
  const cp=document.createElement('button'); cp.className='btn sec'; cp.style.marginTop='6px'; cp.style.padding='4px 8px'; cp.style.fontSize='12px';
  cp.textContent=ZH?'复制':'Copy'; cp.onclick=()=>navigator.clipboard&&navigator.clipboard.writeText(n.text);
  div.append(m,body,cp); list.appendChild(div);
 }
}
async function sendClip(){
 const ta=document.getElementById('clipIn'); if(!ta.value.trim())return;
 await fetch('/api/clipboard',{method:'POST',body:ta.value}); ta.value=''; loadClip();
}
document.getElementById('fileIn').onchange=e=>uploadFiles(e.target.files);
const drop=document.getElementById('drop');
drop.ondragover=e=>{e.preventDefault();drop.classList.add('over');};
drop.ondragleave=()=>drop.classList.remove('over');
drop.ondrop=e=>{e.preventDefault();drop.classList.remove('over');uploadFiles(e.dataTransfer.files);};
loadDir('/');
</script></body></html>"""
    }

    companion object {
        private const val TAG = "WebCompanionServer"
    }
}
