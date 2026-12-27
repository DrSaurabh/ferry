package app.ferry

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.mediaAccess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3 Ph52 (design §7): with access to selected photos only (host step), Ferry can't count: Android's yes is told without a number. */
@RunWith(AndroidJUnit4::class)
class DeletePartialAccessTest {
    private val h = DeleteHelpers

    @After fun tidy() = h.tidy()

    @Test fun noNumber() {
        val ctx = Probe.context
        assertEquals("host step", MediaAccess.Partial, mediaAccess(ctx))
        val name = "partial-${System.currentTimeMillis()}.jpg"
        val cr = ctx.contentResolver
        val u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", name); put("mime_type", "image/jpeg"); put("relative_path", "Pictures/DelPartial"); put("is_pending", 1)
        })!!
        cr.openOutputStream(u)!!.use { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        cr.update(u, ContentValues().apply { put("is_pending", 0) }, null, null)
        h.open().use { sc ->
            val run = h.send(sc, h.prepare(listOf(DeleteHelpers.Photo(ContentUris.parseId(u), name, u, 0, 0))))
            h.tapDelete()
            h.waitReady(1)
            h.tapMove(1)
            h.question()
            h.answer(allow = true)
            assertFalse(h.waitOver(run).counted)
            SendHelpers.waitText(ctx.getString(R.string.delete_confirmed))
            Shots.take("delete-confirmed-no-number")
            assertNull("it is out of the gallery", h.photos("DelPartial").firstOrNull { it.name == name })
        }
    }
}
