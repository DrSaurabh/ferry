package app.ferry

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.files.FreeNames
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsSort
import app.ferry.media.DownloadSinks
import app.ferry.probe.Probe
import app.ferry.share.DownloadsAccess
import app.ferry.share.PhotosSource
import app.ferry.ui.common.MediaAccess
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 2.3 Ph46 (rule 0, clauses 3, 6, 10; design §3.3): the phone's photos as other devices see them; a key opens only what the list shows. */
@RunWith(AndroidJUnit4::class)
class PhoneSourcesTest {
    private val cr get() = Probe.context.contentResolver
    private val stamp = "ps" + System.currentTimeMillis() % 10_000_000
    private val source = PhotosSource(Probe.context, allowed = { MediaAccess.Full })
    private val made = mutableListOf<Pair<Uri?, File?>>()

    @After fun tidy() = made.forEach { (u, f) -> runCatching { if (u != null) cr.delete(u, null, null) }; f?.delete() }

    private fun jpeg(colour: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    /** A photo in `Pictures/<album>`; its MediaStore id. */
    private fun photo(album: String, name: String, bytes: ByteArray, pending: Boolean = false): Long {
        if (Build.VERSION.SDK_INT >= 29) {
            val u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put("_display_name", name); put("mime_type", "image/jpeg"); put("relative_path", "Pictures/$album"); put("is_pending", 1)
            })!!
            made += u to null
            cr.openOutputStream(u)!!.use { it.write(bytes) }
            if (!pending) cr.update(u, ContentValues().apply { put("is_pending", 0) }, null, null)
            return ContentUris.parseId(u)
        }
        @Suppress("DEPRECATION")
        val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "$album/$name").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        var u: Uri? = null
        val done = CountDownLatch(1)
        MediaScannerConnection.scanFile(Probe.context, arrayOf(f.path), arrayOf("image/jpeg")) { _, x -> u = x; done.countDown() }
        done.await(20, TimeUnit.SECONDS)
        made += u to f
        return ContentUris.parseId(checkNotNull(u) { "not scanned" })
    }

    private fun entries(vararg parts: String) = source.list(parts.toList(), FsSort.Name, 0, 500).entries
    /** Every photo, page by page: on a second attempt the emulator still has the 1,500 photos of a later class. */
    private fun all(): List<FsEntry> = buildList {
        do {
            val page = source.list(listOf("all"), FsSort.Name, size, 500).entries
            addAll(page)
        } while (page.size == 500)
    }
    private fun album(name: String): FsEntry = entries().single { it.name == name }
    private fun read(vararg parts: String): ByteArray = source.open(parts.toList()).let { f -> f.source.openAt(0).use { it.readBytes() }.also { assertEquals(f.size, it.size.toLong()) } }

    private fun assertNotThere(what: String, vararg parts: String) {
        for ((how, call) in listOf<Pair<String, () -> Any?>>("open" to { source.open(parts.toList()) }, "thumb" to { source.thumb(parts.toList(), 256) })) try {
            call()
            fail("$what: $how gave something")
        } catch (e: FsRefused) {
            assertEquals("$what: $how", "404 not_found", "${e.status} ${e.reason}")
        }
    }

    @Test fun albumsAndPhotosWithTheirKeys() {
        val (x, y) = jpeg(0xff336699.toInt()) to jpeg(0xff996633.toInt())
        val a = photo("$stamp A", "$stamp same.jpg", x)
        val b = photo("$stamp B", "$stamp same.jpg", y)
        val top = entries()
        assertEquals("All" to "all", top[0].name to top[0].key)
        assertTrue(top.all { it.isFolder && it.key != null })
        val (albumA, albumB) = album("$stamp A") to album("$stamp B")
        val one = entries(albumA.key!!).single()
        assertEquals("i$a", one.key)
        assertEquals("$stamp same.jpg", one.name)
        assertEquals(FsKind.PHOTO, one.kind)
        assertEquals(x.size.toLong(), one.size)
        assertTrue(one.thumb && one.mtimeMs > 0)
        assertEquals(listOf("Photos and videos", "$stamp A"), source.list(listOf(albumA.key!!), FsSort.Name, 0, 500).path)
        // two of one name are two photos
        assertArrayEquals(x, read(albumA.key!!, "i$a"))
        assertArrayEquals(y, read(albumB.key!!, "i$b"))
        assertArrayEquals(y, read("all", "i$b"))
        val thumb = source.thumb(listOf("all", "i$a"), 256)!!
        assertEquals(0xff.toByte() to 0xd8.toByte(), thumb[0] to thumb[1])
        assertNotThere("the photo of another album", albumA.key!!, "i$b")
    }

    @Test fun allIsNewestFirstAndInPages() {
        repeat(3) { photo("$stamp P", "$stamp $it.jpg", jpeg(it)) }
        val whole = source.list(listOf("all"), FsSort.Name, 0, 500)
        assertEquals(whole.entries.map { it.mtimeMs }.sortedDescending(), whole.entries.map { it.mtimeMs })
        val pages = (0 until minOf(5, whole.total)).map { source.list(listOf("all"), FsSort.Date, it, 1) }
        assertEquals(whole.entries.take(pages.size).map { it.key }, pages.map { it.entries.single().key })
        assertTrue(pages.all { it.total == whole.total })
        assertEquals(0, source.list(listOf("all"), FsSort.Name, whole.total, 500).entries.size)
        Probe.record("photos_source", "sdk=${Build.VERSION.SDK_INT} photos=${whole.total} albums=${entries().size - 1}")
    }

    @Test fun whatTheListDoesNotShowCannotBeOpened() {
        val shown = photo("$stamp S", "$stamp shown.jpg", jpeg(1))
        assertNotNull(source.open(listOf("all", "i$shown")))
        for (key in listOf("i999999999", "v$shown", "x$shown", "i", "$shown", "i$shown OR 1=1", "i-1", "I$shown", "all", "i٣")) assertNotThere(key, "all", key)
        for (al in listOf("b999999999", "b", "ball", "b1 OR 1=1", "All", "")) assertNotThere("album '$al'", al, "i$shown")
        assertNotThere("the album alone", "all")
        assertNotThere("something below a photo", "all", "i$shown", "i$shown")
        for (bad in listOf(listOf("b999999999"), listOf("x"), listOf("all", "i$shown"))) try {
            source.list(bad, FsSort.Name, 0, 500)
            fail("listed $bad")
        } catch (e: FsRefused) {
            assertEquals(404, e.status)
        }
        if (Build.VERSION.SDK_INT < 29) return
        val arriving = photo("$stamp S", "$stamp arriving.jpg", jpeg(2), pending = true)
        assertNotThere("a photo that is still arriving", "all", "i$arriving")
        // another kind of file has an id of the same table
        val doc = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", "$stamp.txt"); put("mime_type", "text/plain"); put("relative_path", "Download/Ferry")
        })!!.also { made += it to null }
        cr.openOutputStream(doc)!!.use { it.write(1) }
        assertNotThere("a document", "all", "i${ContentUris.parseId(doc)}")
        if (Build.VERSION.SDK_INT < 30) return
        val trashed = photo("$stamp S", "$stamp trashed.jpg", jpeg(3))
        assertArrayEquals(jpeg(3), read("all", "i$trashed"))
        cr.update(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, trashed), ContentValues().apply { put("is_trashed", 1) }, null, null)
        assertNotThere("a photo in the trash", "all", "i$trashed")
        assertEquals(listOf("i$shown"), entries(album("$stamp S").key!!).map { it.key })
    }

    @Test fun whatTheOthersAreTold() {
        assertEquals("partial", PhotosSource(Probe.context, allowed = { MediaAccess.Partial }, seesAll = { false }).note())
        val chosen = PhotosSource(Probe.context, allowed = { MediaAccess.Partial }, seesAll = { true }) // CO303
        assertEquals("no_access" to 0, chosen.list(emptyList(), FsSort.Name, 0, 500).let { it.note to it.entries.size })
        val none = PhotosSource(Probe.context, allowed = { MediaAccess.None })
        val l = none.list(emptyList(), FsSort.Name, 0, 500)
        assertEquals("no_access", l.note)
        assertEquals(0, l.entries.size)
        try {
            none.open(listOf("all", "i1"))
            fail()
        } catch (e: FsRefused) {
            assertEquals("no_access", e.reason)
        }
        assertEquals(if (Build.VERSION.SDK_INT < 29 || SendHelpers.hasLocationPermission()) null else "no_location", source.note())
    }

    /** Clause 3: the location stays in; the bytes are the file's own. The photo is pushed by the suite and belongs to nobody. */
    @Test fun aPhotoWithItsLocationByteForByte() {
        val name = SendHelpers.gpsName
        SendHelpers.waitUntil("$name in the list", 30_000) { all().any { it.name == name } }
        val e = all().first { it.name == name }
        assertNull(source.note())
        assertEquals(Probe.arg("gpsSha", ""), FreeNames.sha256(read("all", e.key!!).inputStream()))
    }

    // ------------------------------------------------------------------ 2.3 Ph48: Downloads

    private val downloads = DownloadsAccess.source(Probe.context)
    private fun inDownloads(vararg parts: String) = downloads.list(parts.toList(), FsSort.Name, 0, 500).entries

    /**
     * Design §3.3, §3.4 on this Android, with the access as it is: the suite has put a PDF and a photo of the shell into
     * `Download/ferry-ci`. Without "All files access" (and on Android 10) the PDF is nowhere, also when somebody asks for it.
     */
    @Test fun downloadsAsOthersSeeThem() {
        val full = DownloadsAccess.full(Probe.context)
        val pdf = Build.VERSION.SDK_INT < 29 || full
        SendHelpers.waitUntil("the photo in Download is in the list", 30_000) { runCatching { inDownloads("ferry-ci") }.getOrNull()?.any { it.name == "other.jpg" } == true }
        val there = inDownloads("ferry-ci")
        Probe.record("downloads_source", "sdk=${Build.VERSION.SDK_INT} full=$full note=${DownloadsAccess.note(Probe.context)} ${there.map { "${it.name} ${it.kind}" }}")
        assertEquals(if (pdf) listOf("other.jpg", "other.pdf") else listOf("other.jpg"), there.map { it.name })
        assertEquals("photo", there[0].kind)
        assertTrue(inDownloads().any { it.name == "ferry-ci" && it.isFolder })
        fun sha(name: String) = SendHelpers.shellSha("/sdcard/Download/ferry-ci/$name")
        val photo = downloads.open(listOf("ferry-ci", "other.jpg"))
        assertEquals(there[0].size, photo.size)
        assertEquals(sha("other.jpg"), FreeNames.sha256(photo.source.openAt(0)))
        if (pdf) assertEquals(sha("other.pdf"), FreeNames.sha256(downloads.open(listOf("ferry-ci", "other.pdf")).source.openAt(0)))
        else nowhere("ferry-ci", "other.pdf")

        // Ferry's own file, saved the way every file arrives
        val bytes = ByteArray(3000) { (it * 7).toByte() }
        val sink = DownloadSinks.sink(Probe.context, "$stamp own.txt", DownloadSinks.Place.Downloads, 1_551_789_296_000)
        sink.open().use { it.write(bytes) }
        val placed = sink.place(null)
        made += (if (Build.VERSION.SDK_INT >= 29) Uri.parse(sink.openUri()) else null) to
            (if (Build.VERSION.SDK_INT >= 29) null else File(DownloadSinks.Place.Downloads.folder(), placed.name))
        val own = inDownloads("Ferry").single { it.name == placed.name }
        assertEquals(3000L to "text", own.size to own.kind)
        val f = downloads.open(listOf("Ferry", placed.name))
        assertArrayEquals(bytes, f.source.openAt(0).use { it.readBytes() })
        assertArrayEquals("a part of it", bytes.drop(2000).toByteArray(), f.source.openAt(2000).use { it.readBytes() })
        assertEquals(1, downloads.list(listOf("Ferry"), FsSort.Date, 0, 1).entries.size)
    }

    private fun nowhere(vararg parts: String) {
        try {
            downloads.open(parts.toList()).source.openAt(0).close()
            fail("${parts.toList()} gave something")
        } catch (e: FsRefused) {
            assertEquals("${parts.toList()}", 404, e.status)
        } catch (e: java.io.IOException) {
            // FsRoutes answers 404
        }
    }

    @Test fun nothingLeadsOutOfDownloads() {
        SendHelpers.waitUntil("a folder", 30_000) { runCatching { inDownloads("ferry-ci") }.isSuccess }
        // the shell makes what an app may not: a hidden file and, where the storage allows it, a link out of the folder
        SendHelpers.shell("cp /sdcard/Download/ferry-ci/other.jpg /sdcard/Download/ferry-ci/.hidden.jpg")
        // it leads to a photo outside; `.nomedia` there: Android 7's scanner follows links, and its rows for the photos behind
        // this one would stay in the gallery when the link is gone (run 51954830464)
        SendHelpers.shell("mkdir -p /sdcard/ferry-outside")
        SendHelpers.shell("touch /sdcard/ferry-outside/.nomedia")
        SendHelpers.shell("cp /sdcard/Download/ferry-ci/other.jpg /sdcard/ferry-outside/secret.jpg")
        val link = SendHelpers.shell("ln -s /sdcard/ferry-outside /sdcard/Download/ferry-ci/way-out")
        Probe.record("downloads_link", link.trim().ifEmpty { "made" })
        try {
            assertTrue(inDownloads("ferry-ci").none { it.name.startsWith(".") || it.name == "way-out" })
            nowhere("ferry-ci", ".hidden.jpg")
            nowhere("ferry-ci", "way-out")
            nowhere("ferry-ci", "way-out", "secret.jpg")
            for (up in listOf("..", ".", "", "../DCIM", "ferry-ci/other.jpg", "/sdcard/DCIM")) nowhere(up)
            nowhere("..", "DCIM")
            nowhere("ferry-ci", "..", "ferry-ci", "other.jpg")
            nowhere("ferry-ci")
            nowhere("ferry-ci%", "other.jpg")
            nowhere("ferry_ci", "other.jpg")
            nowhere("ferry-ci", "other.jpg", "x")
            for (bad in listOf(listOf(".."), listOf("nope"), listOf("ferry-ci", "other.jpg"), listOf("ferry-ci", "way-out"))) try {
                downloads.list(bad, FsSort.Name, 0, 500)
                fail("listed $bad")
            } catch (e: FsRefused) {
                assertEquals(404, e.status)
            }
        } finally {
            SendHelpers.shell("rm -f /sdcard/Download/ferry-ci/.hidden.jpg /sdcard/Download/ferry-ci/way-out")
            SendHelpers.shell("rm -rf /sdcard/ferry-outside")
        }
    }
}
