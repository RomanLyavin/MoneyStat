package moneystat.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class GitHubUpdateTest {

    @Test
    fun normalizeTag_stripsPrefixAndSuffix() {
        assertEquals("1.2.3", GitHubUpdate.normalizeTag("v1.2.3"))
        assertEquals("1.2.3", GitHubUpdate.normalizeTag("V1.2.3-beta"))
        assertEquals("1.2.3", GitHubUpdate.normalizeTag(" 1.2.3+build "))
    }

    @Test
    fun compareVersions_handlesDifferentLengths() {
        assertTrue(GitHubUpdate.isNewer("1.8.4", "1.8.3"))
        assertTrue(GitHubUpdate.isNewer("1.10.0", "1.9.9"))
        assertFalse(GitHubUpdate.isNewer("1.8.3", "1.8.3"))
        assertFalse(GitHubUpdate.isNewer("1.8", "1.8.0"))
        assertEquals(0, GitHubUpdate.compareVersions("bad", "1.0"))
    }

    @Test
    fun parseChecksum_acceptsSha256sumFormatOnly() {
        val hex = "a".repeat(64)
        assertEquals(hex, GitHubUpdate.parseChecksum("$hex  MoneyStat-1.8.4.apk\n"))
        assertNull(GitHubUpdate.parseChecksum("not-a-hash"))
        assertNull(GitHubUpdate.parseChecksum("a".repeat(63)))
        assertNull(GitHubUpdate.parseChecksum("g".repeat(64)))
    }

    @Test
    fun sha256_matchesMessageDigest() {
        val file = File.createTempFile("moneystat-sha", ".bin")
        try {
            file.writeBytes("hello".toByteArray())
            val expected = MessageDigest.getInstance("SHA-256")
                .digest("hello".toByteArray())
                .joinToString("") { "%02x".format(it) }
            assertEquals(expected, GitHubUpdate.sha256(file))
        } finally {
            file.delete()
        }
    }
}
