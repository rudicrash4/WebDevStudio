package id.webdev.studio.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LfsUtilTest {
    @Test fun pointerFormat() {
        assertEquals("version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 12\n", LfsUtil.pointer("abc", 12))
    }

    @Test fun sha256Streaming() {
        val (oid, size) = LfsUtil.hashStream("abc".byteInputStream())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", oid)
        assertEquals(3L, size)
    }

    @Test fun gitBlobSha() {
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", LfsUtil.gitBlobSha("hello\n".toByteArray()))
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", LfsUtil.gitBlobSha(ByteArray(0)))
    }

    @Test fun attrPatternEscapes() {
        assertEquals("dir/my[[:space:]]file.bin", LfsUtil.attrPattern("dir/my file.bin"))
        assertEquals("a\\#b\\*c.zip", LfsUtil.attrPattern("a#b*c.zip"))
    }

    @Test fun mergeAttributesAddsOnceAndKeepsExisting() {
        val m1 = LfsUtil.mergeAttributes("*.png binary\n", listOf("big/a.zip", "big/b.zip"))!!
        assertEquals("*.png binary\nbig/a.zip filter=lfs diff=lfs merge=lfs -text\nbig/b.zip filter=lfs diff=lfs merge=lfs -text\n", m1)
        assertNull(LfsUtil.mergeAttributes(m1, listOf("big/a.zip")))
        assertEquals("x.bin filter=lfs diff=lfs merge=lfs -text\n", LfsUtil.mergeAttributes(null, listOf("x.bin")))
    }

    @Test fun lfsDecision() {
        assertTrue(LfsUtil.isLfs(30_000_000, 25_000_000, "a.txt", emptySet()))
        assertFalse(LfsUtil.isLfs(1_000, 25_000_000, "a.txt", emptySet()))
        assertTrue(LfsUtil.isLfs(1_000, 25_000_000, "model.GLB", setOf("glb")))
        assertFalse(LfsUtil.isLfs(0, 1, "empty.zip", setOf("zip")))
        assertEquals(setOf("zip", "mp4", "psd"), LfsUtil.parseExtensions(" .zip, *.mp4;PSD "))
    }

    @Test fun parseRepoUrl() {
        val want = "rudicrash4" to "WebDevStudio"
        assertEquals(want, LfsUtil.parseRepoUrl("https://github.com/rudicrash4/WebDevStudio.git"))
        assertEquals(want, LfsUtil.parseRepoUrl("https://github.com/rudicrash4/WebDevStudio"))
        assertEquals(want, LfsUtil.parseRepoUrl("git@github.com:rudicrash4/WebDevStudio.git"))
        assertEquals(want, LfsUtil.parseRepoUrl("https://rudicrash4:ghp_xxx@github.com/rudicrash4/WebDevStudio.git"))
        assertEquals(want, LfsUtil.parseRepoUrl("rudicrash4/WebDevStudio"))
        assertNull(LfsUtil.parseRepoUrl("https://github.com/only-user"))
        assertNull(LfsUtil.parseRepoUrl(""))
    }
}
