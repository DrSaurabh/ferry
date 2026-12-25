package app.ferry.core.model

import app.ferry.core.FerryJson
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRoots
import app.ferry.core.fs.child
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3 Ph44 (plan §2.1, §2.2): the new fields are read, missing ones are null, and nothing new is sent when there is none. */
class JsonModels23Test {
    private inline fun <reified T> read(s: String): T = FerryJson.decodeFromString(s)

    @Test fun newFields() {
        assertEquals("0123456789abcdef", read<PcInfo>("""{"app":"ferry","id":"0123456789abcdef"}""").id)
        assertEquals("0123456789abcdef", read<DiscoveryReply>("""{"id":"0123456789abcdef"}""").id)
        val up = read<UploadReply>("""{"result":"skipped","loc":{"root":"C","parts":["a","b.jpg"]},"date_kept":false}""")
        assertEquals(FsLoc("C", listOf("a", "b.jpg")), up.loc)
        assertEquals(false, up.dateKept)
        assertEquals(FsLoc("inbox", listOf("x")), read<CheckResult>("""{"duplicate":"x","loc":{"root":"inbox","parts":["x"]}}""").loc)
        assertEquals("no_access", read<FsRoots>("""{"roots":[],"note":"no_access"}""").note)
        val l = read<FsListing>("""{"entries":[{"name":"Camera","kind":"folder","key":"b12"},{"name":"b"}],"note":"partial"}""")
        assertEquals("partial", l.note)
        assertEquals(FsLoc("photos", listOf("b12")), FsLoc("photos").child(l.entries[0]))
        assertEquals(FsLoc("photos", listOf("b")), FsLoc("photos").child(l.entries[1]))
    }

    @Test fun answersOf22HaveNone() {
        assertNull(read<PcInfo>("""{"app":"ferry","protocol":2}""").id)
        val up = read<UploadReply>("""{"result":"saved","saved_as":"a","bytes":1,"verified":true}""")
        assertNull(up.loc)
        assertNull(up.dateKept)
        assertNull(read<CheckResult>("""{"duplicate":null}""").loc)
        assertNull(read<FsListing>("""{"entries":[],"total":0}""").note)
    }

    @Test fun nothingNewIsSentWhenThereIsNone() {
        assertEquals("""{"result":"saved","saved_as":"a","bytes":1}""", FerryJson.encodeToString(UploadReply("saved", "a", 1)))
        assertEquals("""{"app":"ferry","protocol":2,"nonce":"n","name":"TV","device_type":"tv","port":8766,"version":"2.3"}""",
            FerryJson.encodeToString(DiscoveryReply(nonce = "n", name = "TV", deviceType = "tv", port = 8766, version = "2.3")))
        assertEquals(false, FerryJson.encodeToString(FsEntry("a")).contains("key"))
        assertEquals(DeviceKey(null, "PC"), read<DeviceKey>(FerryJson.encodeToString(DeviceKey(null, "PC"))))
    }
}
