package id.webdev.studio.github

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import id.webdev.studio.WebDevApp
import id.webdev.studio.fs.SafFs
import id.webdev.studio.services.UploadService
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

object NetUtil {
    fun isOnline(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork
        val caps = if (n != null) cm.getNetworkCapabilities(n) else null
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) { true }
}

class SavedItem(val uri: String, val name: String, val isDir: Boolean, val size: Long)

/** Satu pekerjaan unggah yang bisa dilanjutkan: sumber, pengaturan, dan jurnal (blob/LFS yang sudah selesai). */
class SavedJob(
    val repoUrl: String, val user: String, val branch: String, val message: String, val subdir: String,
    val lfsEnabled: Boolean, val lfsMb: Int, val lfsExt: String, val items: List<SavedItem>,
    val blobs: MutableSet<String> = HashSet(), val lfs: MutableSet<String> = HashSet()
) {
    fun toJson(): String = JSONObject().put("repoUrl", repoUrl).put("user", user).put("branch", branch).put("message", message)
        .put("subdir", subdir).put("lfsEnabled", lfsEnabled).put("lfsMb", lfsMb).put("lfsExt", lfsExt)
        .put("items", JSONArray().also { a -> items.forEach { a.put(JSONObject().put("uri", it.uri).put("name", it.name).put("isDir", it.isDir).put("size", it.size)) } })
        .put("blobs", JSONArray(blobs.toList())).put("lfs", JSONArray(lfs.toList())).toString()

    companion object {
        fun fromJson(t: String): SavedJob? = try {
            val o = JSONObject(t)
            val ia = o.getJSONArray("items")
            SavedJob(o.getString("repoUrl"), o.optString("user"), o.optString("branch"), o.optString("message"), o.optString("subdir"),
                o.optBoolean("lfsEnabled", true), o.optInt("lfsMb", 25), o.optString("lfsExt"),
                (0 until ia.length()).map { ia.getJSONObject(it).let { x -> SavedItem(x.getString("uri"), x.getString("name"), x.getBoolean("isDir"), x.optLong("size", -1)) } },
                o.optJSONArray("blobs")?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } } ?: HashSet(),
                o.optJSONArray("lfs")?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } } ?: HashSet())
        } catch (_: Exception) { null }
    }
}

/**
 * Menjalankan unggahan di thread sendiri (bukan di ViewModel/Activity) dan menjaga proses tetap hidup lewat [UploadService],
 * sehingga unggahan terus berjalan saat aplikasi di latar belakang. Pekerjaan disimpan agar bisa dilanjutkan.
 */
class UploadCenter(private val app: WebDevApp) {
    var busy by mutableStateOf<String?>(null)
    var result by mutableStateOf<Result<UploadResult>?>(null)
    /** Pekerjaan yang belum selesai (gagal / aplikasi dimatikan) dan bisa dilanjutkan. */
    var pending by mutableStateOf<SavedJob?>(null)
    @Volatile var cancel = false

    private val prefs = app.getSharedPreferences("upload_job", Context.MODE_PRIVATE)
    init { pending = prefs.getString("job", null)?.let { SavedJob.fromJson(it) } }

    private fun persist(job: SavedJob) { try { prefs.edit().putString("job", job.toJson()).apply() } catch (_: Exception) {} }
    private fun clearSaved() { prefs.edit().remove("job").apply() }

    fun discardPending() { pending = null; clearSaved() }
    fun clearResult() { result = null }
    fun cancelUpload() { cancel = true }

    private var lastNotif = 0L
    private fun setBusy(m: String) {
        busy = m
        val now = System.currentTimeMillis()
        if (now - lastNotif > 1000) { lastNotif = now; UploadService.update(app, m) }
    }

    /** [tokenInput] kosong = pakai token tersimpan (mis. saat melanjutkan). */
    fun start(job: SavedJob, tokenInput: String) {
        if (busy != null) return
        cancel = false; result = null; pending = null; busy = "Memulai…"
        persist(job)
        UploadService.start(app)
        thread(name = "github-upload", isDaemon = false) {
            val res = runCatching { execute(job, tokenInput.trim().ifEmpty { app.vault.load() ?: "" }) }
            val failure = res.exceptionOrNull()
            if (failure == null) clearSaved()
            else if (failure.message == "Dibatalkan") clearSaved()
            else { persist(job); pending = job }
            result = res
            busy = null
            UploadService.finish(app, res.fold({ it.message }, { "Terhenti: ${it.message}. Buka aplikasi lalu ketuk Lanjutkan." }), res.isSuccess)
        }
    }

    private fun execute(job: SavedJob, token: String): UploadResult {
        val parsed = GitHubClient.parseRepoUrl(job.repoUrl) ?: throw GitHubException("Link repo tidak valid. Contoh: https://github.com/username/repo.git")
        if (token.isEmpty()) throw GitHubException("Token belum diisi")
        val client = GitHubClient(token)
        client.cancelled = { cancel }
        client.online = { NetUtil.isOnline(app) }
        client.status = { setBusy(it) }
        client.knownBlobs = job.blobs
        client.knownLfs = job.lfs
        var lastSave = System.currentTimeMillis()
        client.onJournal = { val n = System.currentTimeMillis(); if (n - lastSave > 2000) { lastSave = n; persist(job) } }

        setBusy("Memverifikasi token…")
        val login = client.login()
        app.vault.save(token); app.vault.login = job.user.trim().ifEmpty { login }
        val owner = parsed.first
        var created = false
        val repo = client.getRepo(owner, parsed.second) ?: run {
            if (!owner.equals(login, true) && !owner.equals(job.user.trim(), true))
                throw GitHubException("Repo $owner/${parsed.second} tidak ditemukan (atau token tidak punya akses).")
            setBusy("Repo belum ada, membuat ${parsed.second} (privat)…")
            created = true
            client.createRepo(parsed.second, true)
        }
        val br = job.branch.trim().ifEmpty { repo.defaultBranch }
        val skipped = ArrayList<String>()
        val list = ArrayList<UploadItem>()
        setBusy("Membaca file…")
        for (sel in job.items) {
            val uri = Uri.parse(sel.uri)
            if (!sel.isDir) list.add(UploadItem(sel.name, sel.size) { app.contentResolver.openInputStream(uri) })
            else try {
                list.addAll(client.collect(SafFs(app, uri), sel.name + "/", skipped) { cancel })
            } catch (e: SecurityException) {
                throw GitHubException("Akses ke folder \"${sel.name}\" hilang. Pilih ulang folder itu lalu unggah lagi.")
            }
        }
        val lfs = LfsConfig(job.lfsEnabled, job.lfsMb.coerceAtLeast(1) * 1_000_000L, LfsUtil.parseExtensions(job.lfsExt))
        val r = client.uploadItems(list, skipped, repo, br, job.message.ifBlank { "Upload dari WebDev Studio" }, job.subdir,
            onProgress = { setBusy(it) }, cancelled = { cancel }, lfs = lfs)
        return if (created) r.copy(message = "Repo baru dibuat (privat). " + r.message) else r
    }
}
