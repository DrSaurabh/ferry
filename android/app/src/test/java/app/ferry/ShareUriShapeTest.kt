package app.ferry

import app.ferry.media.ShareResolver
import app.ferry.media.ShareResolver.Kind
import app.ferry.media.ShareResolver.Ref
import app.ferry.media.ShareResolver.StreamFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2 (B11, design §6.1 step 1, M217(1, 4)): every `content://media/<volume>/…/<id>` path form gives the volume and
 * the id; the typed query runs on that volume's Files table; below API 29 the volume is `external`; a typed query
 * that returns nothing is the normal step `typed_unavailable`.
 */
class ShareUriShapeTest {
    private class Lookup(val types: Map<Pair<String, Long>, Int>) : ShareResolver.MediaLookup {
        val asked = mutableListOf<Pair<String, Long>>()
        override fun mediaType(volume: String, id: Long): Int? { asked += volume to id; return types[volume to id] }
        override fun mediaUri(uri: String): Ref? = null
        override fun dataPath(uri: String): Ref? = null
        override fun stream(uri: String) = StreamFacts("IMG_1.jpg", 5000, null, hasMakeModel = true, hasGps = false)
        override fun candidates(name: String, size: Long) = emptyList<ShareResolver.Candidate>()
        override fun size(ref: Ref): Long? = 5000
    }

    private fun id(uri: String) = ShareResolver.mediaId(ShareResolver.shape(uri))

    @Test fun everyPathFormGivesVolumeAndId() {
        assertEquals("external" to 12L, id("content://media/external/images/media/12"))
        assertEquals("external" to 13L, id("content://media/external/video/media/13"))
        assertEquals("external" to 14L, id("content://media/external/file/14"))
        assertEquals("external_primary" to 1000000041L, id("content://media/external_primary/file/1000000041"))
        assertEquals("external_primary" to 15L, id("content://media/external_primary/images/media/15?requireOriginal=1"))
        assertEquals("3a5f-1c0e" to 16L, id("content://media/3a5f-1c0e/file/16"))
    }

    @Test fun notMediaStoreIds() {
        assertNull("photo picker", id("content://media/picker/0/com.android.providers.media.photopicker/media/1000000033"))
        assertNull("other authority", id("content://com.vivo.gallery.fileprovider/root/DCIM/42"))
        assertNull("no id", id("content://media/external/images/media"))
        assertNull("not a number", id("content://media/external/file/abc"))
    }

    @Test fun externalPrimaryFileIsResolvedOnItsOwnVolume() { // the vivo Gallery shape (B11)
        val l = Lookup(mapOf(("external_primary" to 41L) to 1))
        val r = ShareResolver.resolve("content://media/external_primary/file/41", l)
        assertEquals(Ref(41, Kind.Image, "external_primary"), r.ref)
        assertEquals("1", r.step)
        assertEquals(listOf("external_primary" to 41L), l.asked)
        assertEquals("image", ShareResolver.typedField(r))
        assertEquals("/external_primary/file/##", ShareResolver.pathShape(ShareResolver.shape("content://media/external_primary/file/41")))
    }

    @Test fun videoRowGivesVideo() {
        val r = ShareResolver.resolve("content://media/external_primary/file/7", Lookup(mapOf(("external_primary" to 7L) to 3)))
        assertEquals(Ref(7, Kind.Video, "external_primary"), r.ref)
        assertEquals("video", ShareResolver.typedField(r))
    }

    @Test fun typedQueryWithNothingIsTypedUnavailable() { // M217(4): Android 14 partial photo access
        val r = ShareResolver.resolve("content://media/external_primary/file/99", Lookup(emptyMap()))
        assertNull(r.ref)
        assertEquals(ShareResolver.TYPED_UNAVAILABLE, r.step)
        assertEquals("unavailable", ShareResolver.typedField(r))
    }

    @Test fun typedVolumeBelowApi29IsExternal() {
        assertEquals("external", ShareResolver.typedVolume("external_primary", 28))
        assertEquals("external", ShareResolver.typedVolume("external_primary", 25))
        assertEquals("external_primary", ShareResolver.typedVolume("external_primary", 29))
        assertEquals("external", ShareResolver.typedVolume("external", 34))
    }

    @Test fun mediaTypes() {
        assertEquals(Kind.Image, ShareResolver.kind(1))
        assertEquals(Kind.Video, ShareResolver.kind(3))
        assertNull("audio", ShareResolver.kind(2))
        assertNull("none", ShareResolver.kind(0))
        assertEquals("none", ShareResolver.typedField(null))
    }
}
