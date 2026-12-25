package app.ferry.core.device

import app.ferry.core.Vectors
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph44 (design §1.1): ids and names, with the vectors the PC's tests read, too (CP309). */
class DeviceNameRuleTest {
    @Test fun namesAreCleanedAsTheVectorsSay() {
        val v = Vectors.read("names.json")
        assertEquals(DeviceName.MAX, v.getValue("max").jsonPrimitive.int)
        val cases = v.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 30)
        for (c in cases) {
            val clean = c.getValue("clean").jsonPrimitive.content
            val what = c.getValue("what").jsonPrimitive.content
            assertEquals(what, clean, DeviceName.clean(c.getValue("raw").jsonPrimitive.contentOrNull))
            assertEquals("$what, cleaned twice", clean, DeviceName.clean(clean))
        }
    }

    @Test fun ids() {
        val v = Vectors.read("ids.json")
        for (s in v.getValue("ok").jsonArray) assertTrue("$s", DeviceId.ok(s.jsonPrimitive.content))
        for (s in v.getValue("bad").jsonArray) assertFalse("$s", DeviceId.ok(if (s is JsonNull) null else s.jsonPrimitive.content))
        for (t in v.getValue("to").jsonArray.map { it.jsonObject }) assertEquals("$t", t.getValue("refused").jsonPrimitive.boolean,
            DeviceId.wrongDevice(t.getValue("own").jsonPrimitive.contentOrNull, t.getValue("header").jsonPrimitive.contentOrNull))
        val many = List(1_000) { DeviceId.new() }
        assertTrue(many.all { DeviceId.ok(it) })
        assertEquals(1_000, many.toSet().size)
    }

    @Test fun keys() {
        assertEquals("0123456789abcdef", DeviceKey("0123456789abcdef", "PC").key)
        assertEquals("name:PC", DeviceKey(null, "PC").key)
    }
}
