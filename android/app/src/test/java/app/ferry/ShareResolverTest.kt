package app.ferry

import app.ferry.media.ShareResolver
import app.ferry.media.ShareResolver.Candidate
import app.ferry.media.ShareResolver.Kind
import app.ferry.media.ShareResolver.Ref
import app.ferry.media.ShareResolver.StreamFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decision table of the share resolution (design §5.2 + M4, M25-C11; Ph14). */
class ShareResolverTest {
    private class Fake(
        val kinds: Map<Long, Kind> = emptyMap(),
        /** 2.2: rows that exist but are neither image nor video (MEDIA_TYPE 2 = audio). */
        val others: Set<Long> = emptySet(),
        val media: Ref? = null,
        val data: Ref? = null,
        val facts: StreamFacts? = null,
        val cands: List<Candidate> = emptyList(),
        val sizes: Map<Long, Long> = emptyMap(),
    ) : ShareResolver.MediaLookup {
        val asked = mutableListOf<String>()
        val volumes = mutableListOf<String>()
        override fun mediaType(volume: String, id: Long): Int? {
            volumes += volume
            return when (kinds[id]) { Kind.Image -> 1; Kind.Video -> 3; null -> if (id in others) 2 else null }
        }
        override fun mediaUri(uri: String): Ref? { asked += "media"; return media }
        override fun dataPath(uri: String): Ref? { asked += "data"; return data }
        override fun stream(uri: String) = facts
        override fun candidates(name: String, size: Long): List<Candidate> { asked += "cands"; return cands }
        override fun size(ref: Ref) = sizes[ref.id]
    }

    private val photo = StreamFacts("IMG_1.jpg", 5000, "2025-01-01 12:00:00", hasMakeModel = true, hasGps = false)
    private val vivo = "content://com.vivo.gallery.fileprovider/root/storage/emulated/0/DCIM/Camera/IMG_1.jpg"

    @Test fun mediaUriIsStep1ByMediaType() {
        val r = ShareResolver.resolve("content://media/external/file/42", Fake(kinds = mapOf(42L to Kind.Video), sizes = mapOf(42L to 5000L), facts = photo))
        assertEquals(Ref(42, Kind.Video), r.ref)
        assertEquals("1", r.step)
        assertEquals(true, r.sizesEqual)
        assertFalse(r.note)
    }

    @Test fun mediaUriThatIsNotImageOrVideoIsSentAsShared() {
        val r = ShareResolver.resolve("content://media/external/audio/media/7", Fake(others = setOf(7L)))
        assertNull(r.ref)
        assertEquals("none", r.step)
    }

    @Test fun fileProviderViaGetMediaUriIsStep2() {
        val f = Fake(media = Ref(9, Kind.Image), facts = photo)
        val r = ShareResolver.resolve(vivo, f)
        assertEquals(Ref(9, Kind.Image), r.ref)
        assertEquals("2", r.step)
        assertEquals(listOf("media"), f.asked)
    }

    @Test fun twoPointOhDataPathStaysAStep() { // [PS15]
        val r = ShareResolver.resolve(vivo, Fake(data = Ref(5, Kind.Image), facts = photo))
        assertEquals("2", r.step)
        assertEquals(Ref(5, Kind.Image), r.ref)
    }

    @Test fun nameSizeDateWithExactlyOneCandidateIsStep3() {
        val f = Fake(facts = photo, cands = listOf(Candidate(Ref(3, Kind.Image), "2025-01-01 12:00:00"), Candidate(Ref(4, Kind.Image), "2024-05-05 10:00:00")))
        val r = ShareResolver.resolve(vivo, f)
        assertEquals(Ref(3, Kind.Image), r.ref)
        assertEquals("3", r.step)
        assertEquals(1, r.candidates)
        assertFalse("resolved: no note", r.note)
    }

    @Test fun twoCandidatesAreSentAsShared() {
        val f = Fake(facts = photo, cands = listOf(Candidate(Ref(3, Kind.Image), "2025-01-01 12:00:00"), Candidate(Ref(4, Kind.Image), null)))
        val r = ShareResolver.resolve(vivo, f)
        assertNull(r.ref)
        assertEquals("none", r.step)
        assertEquals(2, r.candidates)
        assertTrue("camera photo without GPS, not resolved: the note", r.note)
    }

    @Test fun evidenceRuleForTheNote() {
        fun note(f: StreamFacts?) = ShareResolver.resolve(vivo, Fake(facts = f)).note
        assertTrue(note(photo))
        assertFalse("has GPS", note(photo.copy(hasGps = true)))
        assertFalse("no Make/Model: not a camera photo", note(photo.copy(hasMakeModel = false)))
        assertFalse("EXIF not readable", note(photo.copy(hasGps = null)))
        assertFalse(note(null))
    }

    @Test fun pickerUriGoesThroughStep2NotStep1() { // M25-C11
        val uri = "content://media/picker/0/com.android.providers.media.photopicker/media/1000000033"
        val f = Fake(kinds = mapOf(1000000033L to Kind.Image), facts = photo, cands = listOf(Candidate(Ref(77, Kind.Image), null)))
        val r = ShareResolver.resolve(uri, f)
        assertEquals("3", r.step)
        assertEquals(Ref(77, Kind.Image), r.ref)
        assertEquals(listOf("media", "data", "cands"), f.asked)
    }

    @Test fun pathShapeHidesNamesAndIds() {
        val s = ShareResolver.shape("content://com.vivo.gallery.fileprovider/root/storage/emulated/0/DCIM/Camera/IMG_20250101_1.jpg")
        assertEquals("content", s.scheme)
        assertEquals("com.vivo.gallery.fileprovider", s.authority)
        assertEquals("/root/storage/emulated/#/DCIM/Camera/*.jpg", ShareResolver.pathShape(s))
        assertEquals("/external/images/media/#####", ShareResolver.pathShape(ShareResolver.shape("content://media/external/images/media/12345")))
    }

    @Test fun exifDates() {
        assertEquals("2025-01-01 12:00:00", ShareResolver.exifDate("2025:01:01 12:00:00"))
        assertNull(ShareResolver.exifDate("0000:00:00 00:00:00"))
        assertNull(ShareResolver.exifDate("yesterday"))
        assertNull(ShareResolver.exifDate(null))
    }
}
