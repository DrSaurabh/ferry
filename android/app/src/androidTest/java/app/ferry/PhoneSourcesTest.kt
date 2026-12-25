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
import app.ferry.probe.Probe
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
    private val source = PhotosSource(Probe.context, access = { MediaAccess.Full })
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
        assertEquals("partial", PhotosSource(Probe.context, access = { MediaAccess.Partial }).note())
        val none = PhotosSource(Probe.context, access = { MediaAccess.None })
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
        SendHelpers.waitUntil("$name in the list", 30_000) { entries("all").any { it.name == name } }
        val e = entries("all").first { it.name == name }
        assertNull(source.note())
        assertEquals(Probe.arg("gpsSha", ""), FreeNames.sha256(read("all", e.key!!).inputStream()))
    }
}
