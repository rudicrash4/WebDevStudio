package id.webdev.studio.github

import id.webdev.studio.fs.ProjectFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.io.InputStream

/** Satu file yang akan diunggah; [path] relatif terhadap akar repo (atau subfolder). */
class UploadItem(val path: String, val size: Long, val open: () -> InputStream?)

data class LfsConfig(val enabled: Boolean = false, val thresholdBytes: Long = 25_000_000L, val extensions: Set<String> = emptySet())

open class GitHubException(message: String, val code: Int = -1) : Exception(message)

/** Gangguan jaringan / server sementara: aman diulang. */
class NetException(message: String) : GitHubException(message)

data class GhRepo(val fullName: String, val defaultBranch: String, val private: Boolean, val empty: Boolean = false)

data class UploadResult(val commitUrl: String?, val uploaded: Int, val unchanged: Int, val skipped: List<String>, val message: String)

/** Klien GitHub REST API minimal (tanpa dependensi) — Git Data API untuk satu commit berisi banyak file. */
class GitHubClient(private val token: String) {

    /** Dibaca oleh pemanggil; diatur sebelum upload untuk mode tahan-putus & resume. */
    @Volatile var cancelled: () -> Boolean = { false }
    var online: () -> Boolean = { true }
    var status: (String) -> Unit = {}
    /** SHA blob yang sudah dibuat di GitHub & oid LFS yang sudah tersimpan (jurnal resume). */
    var knownBlobs: MutableSet<String> = HashSet()
    var knownLfs: MutableSet<String> = HashSet()
    var onJournal: () -> Unit = {}

    private fun checkCancel() { if (cancelled()) throw GitHubException("Dibatalkan") }

    /** Tunggu sampai ada jaringan lalu jeda (backoff) sebelum mencoba lagi. Tidak pernah menyerah selama pengguna belum membatalkan. */
    private fun pause(attempt: Int, why: String) {
        while (!online()) { checkCancel(); status("Tidak ada koneksi — menunggu jaringan… (progres tersimpan, akan lanjut otomatis)"); Thread.sleep(2000) }
        val secs = minOf(30, 2 shl minOf(attempt, 4))
        for (s in secs downTo 1) { checkCancel(); status("$why — mencoba lagi ${s} dtk"); Thread.sleep(1000) }
    }

    private fun waitSeconds(s: Int, why: String) {
        for (i in s downTo 1) { checkCancel(); status("$why — lanjut ${i} dtk"); Thread.sleep(1000) }
    }

    private fun call(method: String, path: String, body: JSONObject? = null): Pair<Int, String> {
        val url = if (path.startsWith("http")) path else "https://api.github.com$path"
        var attempt = 0
        while (true) {
            checkCancel()
            attempt++
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 20_000; c.readTimeout = 180_000
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                c.setRequestProperty("User-Agent", "WebDevStudio-Android")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
                if ((code == 502 || code == 503 || code == 504) && attempt < 8) { pause(attempt, "Server GitHub sibuk (HTTP $code)"); continue }
                if ((code == 403 || code == 429) && attempt < 5) {
                    val ra = c.getHeaderField("Retry-After")?.toIntOrNull()
                    val reset = if (c.getHeaderField("x-ratelimit-remaining") == "0") c.getHeaderField("x-ratelimit-reset")?.toLongOrNull() else null
                    val wait = ra ?: reset?.let { (it - System.currentTimeMillis() / 1000 + 2).toInt() }
                    if (wait != null && wait in 1..900) { waitSeconds(wait, "Kena batas laju GitHub"); continue }
                }
                return code to text
            } catch (e: java.io.IOException) {
                if (attempt >= 40) throw GitHubException("Tidak dapat terhubung ke GitHub: ${e.message}")
                pause(attempt, "Koneksi terputus")
                continue
            } finally { c.disconnect() }
        }
    }

    private fun ok(r: Pair<Int, String>, what: String): JSONObject {
        if (r.first in 200..299) return if (r.second.isBlank()) JSONObject() else JSONObject(r.second)
        val msg = runCatching { JSONObject(r.second).optString("message") }.getOrDefault("")
        val hint = when (r.first) {
            401 -> " (token tidak valid / kedaluwarsa)"
            403 -> " (token tidak punya izin atau terkena rate limit)"
            404 -> " (tidak ditemukan, atau token tanpa akses ke repo ini)"
            else -> ""
        }
        throw GitHubException("$what gagal: HTTP ${r.first} $msg$hint", r.first)
    }

    fun login(): String = ok(call("GET", "/user"), "Verifikasi token").getString("login")

    fun listRepos(): List<GhRepo> {
        val out = ArrayList<GhRepo>()
        for (page in 1..3) {
            val r = call("GET", "/user/repos?per_page=100&sort=pushed&affiliation=owner,collaborator&page=$page")
            if (r.first !in 200..299) { ok(r, "Daftar repo") }
            val arr = JSONArray(r.second)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val perms = o.optJSONObject("permissions")
                if (perms != null && !perms.optBoolean("push", false)) continue
                out.add(GhRepo(o.getString("full_name"), o.optString("default_branch", "main"), o.optBoolean("private"), o.optInt("size", 0) == 0))
            }
            if (arr.length() < 100) break
        }
        return out
    }

    /** Mengembalikan null bila repo tidak ada (404). */
    fun getRepo(owner: String, name: String): GhRepo? {
        val r = call("GET", "/repos/$owner/$name")
        if (r.first == 404) return null
        val o = ok(r, "Baca repo")
        val perms = o.optJSONObject("permissions")
        if (perms != null && !perms.optBoolean("push", false)) throw GitHubException("Token/akun tidak punya izin menulis ke $owner/$name")
        return GhRepo(o.getString("full_name"), o.optString("default_branch", "main"), o.optBoolean("private"), o.optInt("size", 0) == 0)
    }

    fun createRepo(name: String, private: Boolean): GhRepo {
        val o = ok(call("POST", "/user/repos", JSONObject().put("name", name).put("private", private)
            .put("auto_init", true).put("description", "Dibuat dari WebDev Studio")), "Buat repo")
        return GhRepo(o.getString("full_name"), o.optString("default_branch", "main"), o.optBoolean("private"))
    }

    private val excludedDirs = setOf(".git", "node_modules", ".gradle", ".idea", "__pycache__")
    private fun excluded(name: String, isDir: Boolean): Boolean =
        if (isDir) name in excludedDirs
        else name == ".DS_Store" || name == "Thumbs.db" || name == ".env" || name.startsWith(".env.") && name != ".env.example" ||
            name.endsWith(".pem") || name.endsWith(".key")

    private fun gitBlobSha(data: ByteArray) = LfsUtil.gitBlobSha(data)

    /** Ambil daftar file dari [fs] (sama dengan aturan pengecualian proyek); path diberi [base] di depannya. */
    fun collect(fs: ProjectFs, base: String, skipped: MutableList<String>, cancelled: () -> Boolean): List<UploadItem> {
        val out = ArrayList<UploadItem>()
        fun walk(dir: String) {
            for (e in fs.list(dir)) {
                if (cancelled()) throw GitHubException("Dibatalkan")
                if (excluded(e.name, e.isDir)) { if (!e.isDir) skipped.add("${base}${e.path} (dikecualikan)"); continue }
                if (e.isDir) walk(e.path) else { val p = e.path; out.add(UploadItem(base + p, e.size) { fs.open(p) }) }
            }
        }
        walk("")
        return out
    }

    /** Unggah isi proyek ([fs]) sebagai satu commit. File > [lfs].threshold memakai Git LFS bila diaktifkan. */
    fun upload(
        fs: ProjectFs, repo: GhRepo, branch: String, message: String, subdir: String,
        onProgress: (String) -> Unit, cancelled: () -> Boolean, lfs: LfsConfig = LfsConfig()
    ): UploadResult {
        val skipped = ArrayList<String>()
        onProgress("Membaca daftar file…")
        val items = collect(fs, "", skipped, cancelled)
        return uploadItems(items, skipped, repo, branch, message, subdir, onProgress, cancelled, lfs)
    }

    private class Prepared(val item: UploadItem, val path: String)

    /**
     * Unggah [items] (file/folder apa pun) sebagai SATU commit lewat Git Data API.
     * File yang sama persis dengan isi repo tidak diunggah ulang; file di repo tidak dihapus.
     * File besar → Git LFS (batch API + pointer + .gitattributes) bila [lfs] aktif.
     */
    fun uploadItems(
        items0: List<UploadItem>, skipped: MutableList<String>, repo: GhRepo, branch: String, message: String, subdir: String,
        onProgress: (String) -> Unit, cancelled: () -> Boolean, lfs: LfsConfig
    ): UploadResult {
        val prefix = subdir.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        // path ganda: yang terakhir menang
        val items = LinkedHashMap<String, UploadItem>().also { m -> items0.forEach { m[prefix + it.path.trimStart('/')] = it } }.map { Prepared(it.value, it.key) }
        if (items.isEmpty()) throw GitHubException("Tidak ada file yang bisa diunggah")
        if (items.size > MAX_FILES) throw GitHubException("Terlalu banyak file (${items.size} > $MAX_FILES). Pecah menjadi beberapa unggahan.")

        // posisi branch
        onProgress("Memeriksa branch $branch…")
        val repoPath = "/repos/${repo.fullName}"
        var ref = call("GET", "$repoPath/git/ref/heads/$branch")
        val parentSha: String
        var createBranch = false
        if (ref.first == 404 || ref.first == 409) {
            val def = call("GET", "$repoPath/git/ref/heads/${repo.defaultBranch}")
            if (def.first == 409 || def.first == 404) {
                // repo benar-benar kosong: Git Data API butuh minimal satu commit -> inisialisasi lewat Contents API
                onProgress("Repo kosong, membuat commit awal…")
                ok(call("PUT", "$repoPath/contents/README.md", JSONObject().put("message", "Initial commit")
                    .put("content", java.util.Base64.getEncoder().encodeToString("# ${repo.fullName.substringAfter('/')}\n".toByteArray()))
                    .put("branch", repo.defaultBranch)), "Inisialisasi repo kosong")
                ref = call("GET", "$repoPath/git/ref/heads/${repo.defaultBranch}")
                parentSha = ok(ref, "Baca branch").getJSONObject("object").getString("sha")
                createBranch = branch != repo.defaultBranch
            } else {
                parentSha = ok(def, "Baca branch default").getJSONObject("object").getString("sha")
                createBranch = true
            }
        } else {
            parentSha = ok(ref, "Baca branch").getJSONObject("object").getString("sha")
        }
        val baseCommit = ok(call("GET", "$repoPath/git/commits/$parentSha"), "Baca commit")
        val baseTreeSha = baseCommit.getJSONObject("tree").getString("sha")

        // tree remote (untuk melewati file yang tidak berubah)
        onProgress("Membandingkan dengan isi repo…")
        val remote = HashMap<String, String>()
        val tr = call("GET", "$repoPath/git/trees/$baseTreeSha?recursive=1")
        if (tr.first in 200..299) {
            val arr = JSONObject(tr.second).optJSONArray("tree") ?: JSONArray()
            for (i in 0 until arr.length()) { val t = arr.getJSONObject(i); if (t.optString("type") == "blob") remote[t.getString("path")] = t.getString("sha") }
        }

        val entries = JSONArray()
        val lfsPaths = ArrayList<String>()
        var uploaded = 0; var unchanged = 0; var lfsCount = 0
        var lfsLogin: String? = null
        fun treeEntry(path: String, blobSha: String) =
            entries.put(JSONObject().put("path", path).put("mode", "100644").put("type", "blob").put("sha", blobSha))
        fun blob(bytes: ByteArray, what: String): String =
            ok(call("POST", "$repoPath/git/blobs", JSONObject().put("content", java.util.Base64.getEncoder().encodeToString(bytes)).put("encoding", "base64")), what).getString("sha")

        items.forEachIndexed { i, pr ->
            if (cancelled()) throw GitHubException("Dibatalkan")
            val path = pr.path; val it = pr.item
            val head = "(${i + 1}/${items.size}) $path"
            onProgress(head)
            val useLfs = lfs.enabled && LfsUtil.isLfs(it.size, lfs.thresholdBytes, path.substringAfterLast('/'), lfs.extensions)
            if (!useLfs) {
                if (it.size > MAX_FILE_BYTES) {
                    skipped.add("$path (${it.size / 1_000_000} MB > ${MAX_FILE_BYTES / 1_000_000} MB — aktifkan Git LFS untuk file ini)")
                    return@forEachIndexed
                }
                val data = try { it.open()?.use { s -> s.readBytes() } } catch (e: Exception) { null }
                if (data == null) { skipped.add("$path (tidak bisa dibaca)"); return@forEachIndexed }
                val sha = gitBlobSha(data)
                if (remote[path] == sha) { unchanged++; return@forEachIndexed }
                if (sha !in knownBlobs) { blob(data, "Unggah $path"); knownBlobs.add(sha); onJournal() }
                treeEntry(path, sha); uploaded++
                return@forEachIndexed
            }
            // ---- Git LFS ----
            val hashed = try { it.open()?.use { s -> LfsUtil.hashStream(s) { n -> if (n % (8L shl 20) < (256L shl 10)) onProgress("$head — hash ${n / 1_000_000} MB") } } } catch (e: Exception) { null }
            if (hashed == null) { skipped.add("$path (tidak bisa dibaca)"); return@forEachIndexed }
            val (oid, size) = hashed
            val pointer = LfsUtil.pointer(oid, size).toByteArray()
            lfsPaths.add(path)
            if (remote[path] == gitBlobSha(pointer)) { unchanged++; return@forEachIndexed }
            val login = lfsLogin ?: login().also { l -> lfsLogin = l }
            lfsUpload(repo, branch, login, oid, size, it, "$head — LFS") { m -> onProgress(m) }
            val psha = gitBlobSha(pointer)
            if (psha !in knownBlobs) { blob(pointer, "Unggah pointer $path"); knownBlobs.add(psha); onJournal() }
            treeEntry(path, psha); uploaded++; lfsCount++
        }
        if (lfsPaths.isNotEmpty()) {
            onProgress("Memperbarui .gitattributes…")
            val existing = remote[".gitattributes"]?.let { sha ->
                val r = call("GET", "$repoPath/git/blobs/$sha")
                if (r.first in 200..299) String(java.util.Base64.getMimeDecoder().decode(JSONObject(r.second).getString("content")), Charsets.UTF_8) else null
            }
            LfsUtil.mergeAttributes(existing, lfsPaths)?.let { merged ->
                treeEntry(".gitattributes", blob(merged.toByteArray(Charsets.UTF_8), "Unggah .gitattributes")); uploaded++
            }
        }
        if (uploaded == 0) return UploadResult(null, 0, unchanged, skipped, "Tidak ada perubahan — repo sudah sama dengan sumber.")

        onProgress("Membuat commit ($uploaded file)…")
        val tree = ok(call("POST", "$repoPath/git/trees", JSONObject().put("base_tree", baseTreeSha).put("tree", entries)), "Buat tree")
        val commit = ok(call("POST", "$repoPath/git/commits", JSONObject().put("message", message).put("tree", tree.getString("sha"))
            .put("parents", JSONArray().put(parentSha))), "Buat commit")
        val newSha = commit.getString("sha")
        if (createBranch) ok(call("POST", "$repoPath/git/refs", JSONObject().put("ref", "refs/heads/$branch").put("sha", newSha)), "Buat branch")
        else ok(call("PATCH", "$repoPath/git/refs/heads/$branch", JSONObject().put("sha", newSha)), "Perbarui branch")
        return UploadResult("https://github.com/${repo.fullName}/commit/$newSha", uploaded, unchanged, skipped,
            "Berhasil: $uploaded file diunggah" + (if (lfsCount > 0) " ($lfsCount lewat Git LFS)" else "") + ", $unchanged tidak berubah.")
    }

    // ------------------------------------------------------------------ Git LFS (batch API, transfer "basic")

    private fun lfsJson(url: String, method: String, login: String, body: JSONObject, extra: Map<String, String> = emptyMap()): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 20_000; c.readTimeout = 120_000
            c.setRequestProperty("Accept", "application/vnd.git-lfs+json")
            c.setRequestProperty("Content-Type", "application/vnd.git-lfs+json")
            c.setRequestProperty("User-Agent", "WebDevStudio-Android")
            val basic = java.util.Base64.getEncoder().encodeToString("$login:$token".toByteArray())
            if (extra.keys.none { it.equals("Authorization", true) }) c.setRequestProperty("Authorization", "Basic $basic")
            extra.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            return code to text
        } catch (e: java.io.IOException) {
            throw NetException("Git LFS: tidak dapat terhubung: ${e.message}")
        } finally { c.disconnect() }
    }

    /** Unggah satu objek LFS. Jaringan putus → tunggu, lalu ulangi file ini dari awal (protokol basic LFS tidak mendukung sambung sebagian). */
    private fun lfsUpload(repo: GhRepo, branch: String, login: String, oid: String, size: Long, item: UploadItem,
                          label: String, progress: (String) -> Unit) {
        if (oid in knownLfs) return
        var attempt = 0
        while (true) {
            checkCancel()
            try {
                lfsUploadOnce(repo, branch, login, oid, size, item, label, progress)
                knownLfs.add(oid); onJournal(); return
            } catch (e: NetException) {
                checkCancel()
                attempt++
                if (attempt >= 60) throw GitHubException("Gagal setelah $attempt percobaan: ${e.message}")
                pause(attempt, "Terputus, file diulang dari awal")
            }
        }
    }

    private fun lfsUploadOnce(repo: GhRepo, branch: String, login: String, oid: String, size: Long, item: UploadItem,
                          label: String, progress: (String) -> Unit) {
        val batchUrl = "https://github.com/${repo.fullName}.git/info/lfs/objects/batch"
        val req = JSONObject().put("operation", "upload").put("transfers", JSONArray().put("basic"))
            .put("ref", JSONObject().put("name", "refs/heads/$branch")).put("hash_algo", "sha256")
            .put("objects", JSONArray().put(JSONObject().put("oid", oid).put("size", size)))
        val r = lfsJson(batchUrl, "POST", login, req)
        if (r.first >= 500) throw NetException("Git LFS batch: HTTP ${r.first}")
        if (r.first !in 200..299) {
            val msg = runCatching { JSONObject(r.second).optString("message") }.getOrDefault("")
            throw GitHubException("Git LFS batch gagal: HTTP ${r.first} $msg" + when (r.first) {
                401, 403 -> " (token tanpa izin tulis, ATAU kuota Git LFS akun habis — cek github.com/settings/billing; token fine-grained perlu izin Contents: Read and write)"
                404 -> " (repo tidak ditemukan atau LFS tidak tersedia)"
                else -> ""
            })
        }
        val obj = JSONObject(r.second).getJSONArray("objects").getJSONObject(0)
        obj.optJSONObject("error")?.let { throw GitHubException("Git LFS: ${it.optString("message")} (kode ${it.optInt("code")})") }
        val actions = obj.optJSONObject("actions") ?: return // objek sudah ada di penyimpanan LFS
        actions.optJSONObject("upload")?.let { up ->
            val href = up.getString("href")
            val hdr = HashMap<String, String>()
            up.optJSONObject("header")?.let { h -> h.keys().forEach { k -> hdr[k] = h.getString(k) } }
            val c = URL(href).openConnection() as HttpURLConnection
            val last = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
            // pengawas: koneksi macet tanpa error (mis. pindah jaringan) → putuskan agar bisa diulang
            val wd = Thread {
                while (true) {
                    try { Thread.sleep(5000) } catch (_: InterruptedException) { return@Thread }
                    if (System.currentTimeMillis() - last.get() > 90_000 || cancelled()) { try { c.disconnect() } catch (_: Exception) {}; return@Thread }
                }
            }.also { it.isDaemon = true; it.start() }
            try {
                c.requestMethod = "PUT"; c.connectTimeout = 30_000; c.readTimeout = 300_000
                c.setRequestProperty("User-Agent", "WebDevStudio-Android")
                if (hdr.keys.none { it.equals("Content-Type", true) }) c.setRequestProperty("Content-Type", "application/octet-stream")
                hdr.forEach { (k, v) -> if (!k.equals("Content-Length", true)) c.setRequestProperty(k, v) }
                c.doOutput = true
                c.setFixedLengthStreamingMode(size)
                var sent = 0L; var lastReport = 0L
                val input = item.open() ?: throw GitHubException("Tidak bisa membaca ${item.path}")
                input.use { src ->
                    c.outputStream.use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = src.read(buf); if (n < 0) break
                            out.write(buf, 0, n); sent += n; last.set(System.currentTimeMillis())
                            if (cancelled()) throw GitHubException("Dibatalkan")
                            if (sent - lastReport >= (2L shl 20)) { lastReport = sent; progress("$label ${sent * 100 / size}% (${sent / 1_000_000}/${size / 1_000_000} MB)") }
                        }
                    }
                }
                if (sent != size) throw GitHubException("Ukuran file berubah saat diunggah (${item.path}); coba lagi")
                last.set(System.currentTimeMillis() + 210_000) // beri waktu server memproses
                val code = c.responseCode
                if (code >= 500) throw NetException("Unggah LFS: HTTP $code")
                if (code !in 200..299) {
                    val t = (c.errorStream ?: c.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) }?.take(300) ?: ""
                    throw GitHubException("Unggah LFS gagal: HTTP $code $t")
                }
            } catch (e: java.io.IOException) {
                throw NetException("Unggah LFS terputus: ${e.message}")
            } finally { wd.interrupt(); c.disconnect() }
        }
        actions.optJSONObject("verify")?.let { v ->
            val hdr = HashMap<String, String>()
            v.optJSONObject("header")?.let { h -> h.keys().forEach { k -> hdr[k] = h.getString(k) } }
            val vr = lfsJson(v.getString("href"), "POST", login, JSONObject().put("oid", oid).put("size", size), hdr)
            if (vr.first >= 500) throw NetException("Verifikasi LFS: HTTP ${vr.first}")
            if (vr.first !in 200..299) throw GitHubException("Verifikasi LFS gagal: HTTP ${vr.first}")
        }
    }

    companion object {
        fun parseRepoUrl(input: String): Pair<String, String>? = LfsUtil.parseRepoUrl(input)
        const val MAX_FILES = 3000
        const val MAX_FILE_BYTES = 25_000_000L
    }
}
