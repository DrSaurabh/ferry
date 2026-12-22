package app.ferry.core.setup

import app.ferry.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Ph32 (M1, CP241/H186): with no PC known the phone gets the PC zip from the public GitHub release — one GET of the
 * release JSON, one GET of the asset, SHA-256 against the API `digest`; mismatch/absent digest → nothing kept.
 * Fake HTTP only (no network on CI unit tests).
 */
class PcZipFetchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zip = Random(7).nextBytes(200_000)
    private val zipUrl = "https://github.com/DrSaurabh/ferry/releases/download/v2.2.400/Ferry-PC-2.2.400.zip"
    private fun sha(b: ByteArray) = Hex.encode(MessageDigest.getInstance("SHA-256").digest(b))

    private fun releaseJson(
        digest: String? = "sha256:" + sha(zip),
        size: Long = zip.size.toLong(),
        url: String = zipUrl,
        names: List<String> = listOf("Ferry-PC-2.2.400.zip"),
    ): String {
        val assets = names.joinToString(",") { n ->
            val d = if (digest == null) "" else ""","digest":"$digest""""
            """{"name":"$n","size":$size,"browser_download_url":"$url"$d}"""
        }
        return """{"tag_name":"v2.2.400","assets":[$assets,{"name":"Ferry.apk","size":5,"browser_download_url":"https://x/Ferry.apk"},{"name":"SHA256SUMS","size":5,"browser_download_url":"https://x/SHA256SUMS"}]}"""
    }

    private class Fake(val answers: Map<String, Pair<Int, ByteArray>>, val finalUrl: (String) -> String = { it }) : HttpGetter {
        val asked = mutableListOf<String>()
        override fun get(url: String, accept: String): Got {
            asked += url
            val (code, body) = answers[url] ?: throw IOException("offline")
            return Got(code, finalUrl(url), ByteArrayInputStream(body))
        }
    }

    private fun fake(json: String, body: ByteArray = zip) =
        Fake(mapOf(PcZipFetch.LATEST_URL to (200 to json.toByteArray()), zipUrl to (200 to body)))

    @Test
    fun matchingDigestKeepsTheZip() {
        val target = tmp.root.resolve("Ferry-PC.zip")
        val f = fake(releaseJson())
        val r = PcZipFetch.fetch(f, target)
        assertEquals(PcZipFetch.Result.Ok(target, sha(zip), "2.2.400"), r)
        assertArrayEquals(zip, target.readBytes())
        assertEquals(listOf(PcZipFetch.LATEST_URL, zipUrl), f.asked) // one GET of the asset
        assertFalse(tmp.root.resolve("Ferry-PC.zip.part").exists())
    }

    @Test
    fun mismatchKeepsNothingAndLeavesTheOldZip() {
        val target = tmp.root.resolve("Ferry-PC.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val bad = zip.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
        val r = PcZipFetch.fetch(fake(releaseJson(), bad), target)
        assertEquals(PcZipFetch.Result.Failed("mismatch"), r)
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        assertFalse(tmp.root.resolve("Ferry-PC.zip.part").exists())
    }

    @Test
    fun absentDigestIsNotServed() {
        val target = tmp.root.resolve("Ferry-PC.zip")
        val f = fake(releaseJson(digest = null))
        assertEquals(PcZipFetch.Result.Failed("no_digest"), PcZipFetch.fetch(f, target))
        assertEquals(listOf(PcZipFetch.LATEST_URL), f.asked) // the zip is never downloaded
        assertFalse(target.exists())
        assertEquals(PcZipFetch.Result.Failed("no_digest"), PcZipFetch.fetch(fake(releaseJson(digest = "md5:abc")), target))
    }

    @Test
    fun badAnswersAndLimits() {
        val t = tmp.root.resolve("Ferry-PC.zip")
        fun why(f: HttpGetter) = (PcZipFetch.fetch(f, t) as PcZipFetch.Result.Failed).why
        assertEquals("offline", why(Fake(emptyMap())))
        assertEquals("no_release", why(Fake(mapOf(PcZipFetch.LATEST_URL to (404 to ByteArray(0))))))
        assertEquals("bad_answer", why(fake("not json")))
        assertEquals("bad_answer", why(fake(releaseJson(names = emptyList<String>().plus("Ferry-PC-x.zip")))))
        assertEquals("bad_answer", why(fake(releaseJson(names = listOf("Ferry-PC-2.2.1.zip", "Ferry-PC-2.2.2.zip")))))
        assertEquals("bad_answer", why(fake(releaseJson(digest = "sha256:XYZ"))))
        assertEquals("too_big", why(fake(releaseJson(size = PcZipFetch.ZIP_MAX + 1))))
        assertEquals("http_url", why(fake(releaseJson(url = "http://github.com/a/Ferry-PC-2.2.400.zip"))))
        // a redirect that ends on plain http is refused too
        val f = Fake(
            mapOf(PcZipFetch.LATEST_URL to (200 to releaseJson().toByteArray()), zipUrl to (200 to zip)),
            finalUrl = { u -> if (u == zipUrl) "http://cdn.example/zip" else u },
        )
        assertEquals("http_url", why(f))
        assertFalse(t.exists())
        // the asset itself larger than ZIP_MAX is cut off (fake stream that never ends)
        val endless = object : HttpGetter {
            override fun get(url: String, accept: String): Got =
                if (url == PcZipFetch.LATEST_URL) Got(200, url, ByteArrayInputStream(releaseJson().toByteArray()))
                else Got(200, url, object : java.io.InputStream() {
                    override fun read(): Int = 0
                    override fun read(b: ByteArray, off: Int, len: Int): Int = len
                })
        }
        assertEquals("too_big", why(endless))
        assertFalse(tmp.root.resolve("Ferry-PC.zip.part").exists())
    }

    @Test
    fun storeServesAFetchedZip() {
        val store = PcZipStore(tmp.newFolder("s"))
        val r = PcZipFetch.fetch(fake(releaseJson()), store.zip) as PcZipFetch.Result.Ok
        store.remember(r.sha256)
        assertEquals(store.zip, store.servable())
        assertTrue(store.zip.length() == zip.size.toLong())
    }

    private class PcFake(val code: Int, val body: ByteArray, val length: Long) : HttpGetter {
        override fun get(url: String, accept: String) = Got(code, url, ByteArrayInputStream(body), length)
    }

    @Test
    fun zipFromThePcIsKeptWithItsHash() {
        val store = PcZipStore(tmp.newFolder("pc"))
        val url = "http://192.168.1.10:8765/api/v1/pc-bundle"
        val r = PcZipFetch.fromPc(PcFake(200, zip, zip.size.toLong()), url, store)
        assertEquals(PcZipFetch.Result.Ok(store.zip, sha(zip), "pc"), r)
        assertEquals(store.zip, store.servable())
        // a PC without a zip, a cut-short answer, no length, too big: nothing new kept, the old zip stays servable
        assertEquals(PcZipFetch.Result.Failed("no_bundle"), PcZipFetch.fromPc(PcFake(404, ByteArray(0), 0), url, store))
        assertEquals(PcZipFetch.Result.Failed("offline"), PcZipFetch.fromPc(PcFake(200, zip.copyOf(1000), zip.size.toLong()), url, store))
        assertEquals(PcZipFetch.Result.Failed("bad_answer"), PcZipFetch.fromPc(PcFake(200, zip, -1), url, store))
        assertEquals(PcZipFetch.Result.Failed("bad_answer"), PcZipFetch.fromPc(PcFake(200, zip, 10), url, store))
        assertEquals(PcZipFetch.Result.Failed("too_big"), PcZipFetch.fromPc(PcFake(200, zip, PcZipFetch.ZIP_MAX + 1), url, store))
        assertEquals(store.zip, store.servable())
        assertFalse(java.io.File(store.zip.path + ".part").exists())
    }

    @Test
    fun fromGitHubRemembersTheDigest() {
        val store = PcZipStore(tmp.newFolder("gh"))
        assertTrue(PcZipFetch.fromGitHub(fake(releaseJson()), store) is PcZipFetch.Result.Ok)
        assertEquals(store.zip, store.servable())
        assertTrue(PcZipFetch.fromGitHub(fake(releaseJson(digest = null)), store) is PcZipFetch.Result.Failed)
        assertEquals(store.zip, store.servable()) // a failed check never touches the kept zip
    }
}
