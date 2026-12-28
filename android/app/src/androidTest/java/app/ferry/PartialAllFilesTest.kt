package app.ferry

import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.fs.FsRefused
import app.ferry.core.fs.FsSort
import app.ferry.probe.Probe
import app.ferry.share.PhotosSource
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.mediaAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Code audit CO303 (rule 0, B4): "Select photos" in Android's question **and** "All files access" for Downloads (both by the host step).
 * What Android answers then is written down; Ferry may not show others a photo that wasn't chosen.
 */
@RunWith(AndroidJUnit4::class)
class PartialAllFilesTest {
    /** All photos and videos Android shows Ferry, and how many of them another app made (nobody chose any of them). */
    private fun rows(): Pair<Int, Int> {
        var all = 0
        var others = 0
        Probe.context.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf("owner_package_name"), "media_type IN (1,3)", null, null)!!.use { c ->
            while (c.moveToNext()) { all++; if (c.getString(0) != Probe.context.packageName) others++ }
        }
        return all to others
    }

    @Test fun nothingThatWasNotChosen() {
        val ctx = Probe.context
        assertEquals("host step", MediaAccess.Partial, mediaAccess(ctx))
        assertTrue("host step", Environment.isExternalStorageManager())
        val (all, others) = rows()
        Probe.record("partial_all_files", "sdk=${Build.VERSION.SDK_INT} selected photos only + all files access: MediaStore shows $all, of other apps $others")
        assertTrue("Android shows photos that nobody chose: $all, $others", others > 0) // if this fails one day, "partial" can be kept as it was
        val s = PhotosSource(ctx)
        val l = s.list(emptyList(), FsSort.Name, 0, 500)
        assertEquals("no_access" to 0, l.note to l.entries.size)
        assertEquals(0, s.list(listOf("all"), FsSort.Name, 0, 500).entries.size)
        val id = ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), null, null, null)!!.use { c -> assertTrue(c.moveToFirst()); c.getLong(0) }
        for ((what, call) in listOf<Pair<String, () -> Any?>>("open" to { s.open(listOf("all", "i$id")) }, "thumb" to { s.thumb(listOf("all", "i$id"), 256) })) try {
            call()
            fail("$what gave a photo")
        } catch (e: FsRefused) {
            assertEquals("no_access", e.reason)
        }
        assertFalse("another phone is told so", s.note() == "partial")
    }
}
