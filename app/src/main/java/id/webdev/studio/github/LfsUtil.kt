package id.webdev.studio.github

import java.io.InputStream
import java.security.MessageDigest

/** Fungsi murni (tanpa dependensi Android) untuk Git LFS & URL repo — diuji unit test di CI. */
object LfsUtil {
    const val POINTER_VERSION = "https://git-lfs.github.com/spec/v1"

    fun pointer(oid: String, size: Long): String = "version $POINTER_VERSION\noid sha256:$oid\nsize $size\n"

    /** SHA-256 (hex) + jumlah byte, dibaca streaming agar file besar tidak memenuhi memori. */
    fun hashStream(input: InputStream, onBytes: (Long) -> Unit = {}): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            md.update(buf, 0, r); total += r
            onBytes(total)
        }
        return md.digest().joinToString("") { "%02x".format(it) } to total
    }

    /** SHA-1 blob Git ("blob <len>\0<isi>") — dipakai untuk melewati file yang tidak berubah. */
    fun gitBlobSha(data: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${data.size}\u0000".toByteArray())
        md.update(data)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Escape pola .gitattributes: spasi → [[:space:]], karakter khusus diberi backslash. */
    fun attrPattern(path: String): String {
        val sb = StringBuilder()
        for (c in path) when (c) {
            ' ' -> sb.append("[[:space:]]")
            '\\', '*', '?', '[', ']', '#', '!' -> sb.append('\\').append(c)
            else -> sb.append(c)
        }
        return sb.toString()
    }

    const val ATTR_SUFFIX = "filter=lfs diff=lfs merge=lfs -text"

    /** Gabungkan aturan LFS ke isi .gitattributes yang sudah ada (tanpa duplikat). Mengembalikan teks baru, atau null bila tak berubah. */
    fun mergeAttributes(existing: String?, paths: Collection<String>): String? {
        val lines = (existing ?: "").split("\n").toMutableList()
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
        val have = lines.map { it.trim().substringBefore(' ') }.toHashSet()
        var changed = false
        for (p in paths.sorted()) {
            val pat = attrPattern(p)
            if (pat in have) continue
            lines.add("$pat $ATTR_SUFFIX"); have.add(pat); changed = true
        }
        return if (changed) lines.joinToString("\n") + "\n" else null
    }

    fun isLfs(sizeBytes: Long, thresholdBytes: Long, name: String, extensions: Set<String>): Boolean {
        if (sizeBytes <= 0) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return sizeBytes > thresholdBytes || (ext.isNotEmpty() && ext in extensions)
    }

    fun parseExtensions(text: String): Set<String> =
        text.split(',', ' ', ';', '\n').map { it.trim().trimStart('.', '*').lowercase() }.filter { it.isNotEmpty() }.toSet()

    /** Terima: https://github.com/u/r(.git), https://user:token@github.com/u/r.git, git@github.com:u/r.git, u/r. */
    fun parseRepoUrl(input: String): Pair<String, String>? {
        var t = input.trim().removeSuffix("/").removeSuffix(".git")
        if (t.isEmpty()) return null
        t = t.substringAfter("github.com:", t)
        t = t.substringAfter("github.com/", t)
        t = t.substringAfterLast('@', t).removePrefix("https://").removePrefix("http://")
        val parts = t.split('/').filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val ok = Regex("[A-Za-z0-9._-]+")
        return if (ok.matches(parts[0]) && ok.matches(parts[1])) parts[0] to parts[1] else null
    }
}
