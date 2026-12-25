package app.ferry.core.fs

import app.ferry.core.Vectors
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.sha256
import app.ferry.core.util.PercentEncode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3 Ph44 (CP309): `testdata/v2.3/fs-contract.json` against `FsRoutes`, as the entries for `device` say. The PC runs the
 * same file in `test_fs_contract.py`; its `format` explains the fields. The sources of phone and TV have their own tests
 * for links and hidden files (Ph46, 48, 53): here the tree is in memory.
 */
class FsContractTest {
    private val contract = Vectors.read("fs-contract.json")
    private val m = FsMemory(OWN)
    private val log = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val server = MiniHttpServer(0, log = { log += it })

    @After fun tearDown() = server.close()

    private fun start(): Int {
        for (item in contract.getValue("tree").jsonArray.map { it.jsonObject }) {
            if ("link" in item || "hidden" in item) continue // left out by every source
            m.source.files[item.getValue("path").jsonArray.map { it.jsonPrimitive.content }] = item.text("text").toByteArray()
        }
        m.routes.install(server)
        return server.start()
    }

    private fun JsonObject.text(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.list(k: String): List<JsonElement> = this[k]?.jsonArray ?: emptyList()
    private fun JsonObject.obj(k: String): Map<String, JsonElement> = this[k]?.jsonObject ?: emptyMap()

    private fun wanted(case: JsonObject) = case.list("expect").map { it.jsonObject }
        .filter { e -> e.list("for").any { it.jsonPrimitive.content == "device" } }.onEach { check("since" !in it) { "not for devices so far" } }

    private fun send(port: Int, case: JsonObject): FsHttp.Reply {
        val headers = mutableListOf<Pair<String, String>>()
        var body = ByteArray(0)
        var size = "0"
        case["body"]?.jsonObject?.let { b ->
            val bytes = b.text("text").toByteArray()
            size = case["size"]?.jsonPrimitive?.content ?: "${bytes.size}"
            body = bytes
            val trailer = b["trailer"]?.jsonPrimitive?.content ?: "none"
            if (trailer != "none") {
                val d = sha256(bytes)
                body += (if (trailer == "wrong") (if (d[0] != '0') "0" else "1") + d.substring(1) else d).toByteArray()
                headers += "X-Ferry-Sha256" to "trailer"
            }
            if (case["length"] is JsonNull) body = ByteArray(0) else headers += "Content-Length" to "${body.size}"
        }
        fun fill(s: String) = s.replace("{root}", m.source.root.id).replace("{own_id}", OWN).replace("{other_id}", OTHER).replace("{size}", size)
        for ((k, v) in case.obj("headers")) headers += k to fill(v.jsonPrimitive.content)
        val q = case["raw_query"]?.let { fill(it.jsonPrimitive.content) }
            ?: case.list("query").joinToString("&") { p -> p.jsonArray[0].jsonPrimitive.content + "=" + PercentEncode.utf8(fill(p.jsonArray[1].jsonPrimitive.content)) }
        val target = case.text("path") + if (q.isEmpty()) "" else "?$q"
        return FsHttp.raw(port, FsHttp.request(case.text("method"), target, headers, body)) ?: error("${case.text("what")}: no answer")
    }

    private fun problems(port: Int, case: JsonObject): List<String> {
        val wanted = wanted(case)
        if (wanted.isEmpty()) return emptyList()
        val r = send(port, case)
        return wanted.flatMap { judge(it, r) }.map { "${case.text("what")}: $it" }
    }

    private fun judge(e: JsonObject, r: FsHttp.Reply): List<String> {
        fun allowed(k: String) = e.getValue(k).let { if (it is JsonArray) it.map { x -> x.jsonPrimitive.content } else listOf(it.jsonPrimitive.content) }
        val j = try { kotlinx.serialization.json.Json.parseToJsonElement(r.text) as? JsonObject } catch (x: IllegalArgumentException) { null }
        fun got(k: String): String? = when (val v = j?.get(k)) { null -> null; is JsonPrimitive -> v.contentOrNull; else -> v.toString() }
        if ("${r.code}" !in allowed("status")) return listOf("status ${r.code}, wanted ${e["status"]} (${r.text.take(200)})")
        val out = mutableListOf<String>()
        if ("reason" in e && got("reason") !in allowed("reason")) out += "reason ${got("reason")}, wanted ${e["reason"]}"
        for ((k, v) in e.obj("json")) if (j?.get(k) != v) out += "$k = ${j?.get(k)}, wanted $v"
        for (k in e.list("json_has")) if (j?.containsKey(k.jsonPrimitive.content) != true) out += "$k is missing"
        for (k in e.list("json_lacks")) if (j?.containsKey(k.jsonPrimitive.content) == true) out += "$k must not be there"
        for ((k, v) in e.obj("json_match")) if (!Regex(v.jsonPrimitive.content).containsMatchIn(got(k).toString())) out += "$k = ${got(k)}"
        for ((k, v) in e.obj("list_has")) for (x in v.jsonArray) if (x !in (j?.get(k)?.jsonArray ?: JsonArray(emptyList()))) out += "$k lacks $x"
        if ("names" in e) {
            val names = j?.get("entries")?.jsonArray?.map { it.jsonObject.getValue("name") }
            if (names != e.list("names")) out += "entries $names"
        }
        if (e["root_listed"]?.jsonPrimitive?.boolean == true && j?.get("roots")?.jsonArray?.none { it.jsonObject.text("id") == m.source.root.id } != false)
            out += "the place isn't listed"
        if ("body" in e && r.text != e.text("body")) out += "body ${r.text.take(200)}"
        for ((k, v) in e.obj("header")) if (r.headers[k.lowercase()] != v.jsonPrimitive.content) out += "header $k = ${r.headers[k.lowercase()]}"
        for (k in e.list("header_has")) if (r.headers[k.jsonPrimitive.content.lowercase()].isNullOrEmpty()) out += "header $k is missing"
        if (contract.text("outside") in r.text) out += "the file outside came out"
        return out
    }

    /** Clauses 6, 10 and 11 of rule 0. */
    @Test fun browsing() {
        val port = start()
        val before = m.source.files.mapValues { it.value.copyOf() }
        val cases = contract.list("browse").map { it.jsonObject }
        assertTrue(cases.count { wanted(it).isNotEmpty() } > 80)
        assertEquals(emptyList<String>(), cases.flatMap { problems(port, it) })
        assertEquals(before.keys, m.source.files.keys)
        for ((k, v) in before) assertArrayEquals(v, m.source.files[k])
        assertEquals(0, m.inbox.files.size)
    }

    @Test fun uploads() {
        val port = start()
        val problems = mutableListOf<String>()
        for (case in contract.list("upload").map { it.jsonObject }) {
            problems += problems(port, case)
            for ((n, t) in case.obj("keeps")) assertEquals(n, t.jsonPrimitive.content, m.inbox.files[n]?.let { String(it) })
            for (n in case.list("absent")) assertNull("${case["what"]}", m.inbox.files[n.jsonPrimitive.content])
        }
        assertEquals(emptyList<String>(), problems)
        assertTrue(m.inbox.files.keys.none { it.contains('/') || it.contains('\\') })
        assertEquals("every file that was begun was placed or given up", emptyList<String>(), log.filter { "handler" in it })
    }

    /** The judge itself: a contract that doesn't fit gives one problem per difference. */
    @Test fun aWrongAnswerIsNoticed() {
        val port = start()
        val case = kotlinx.serialization.json.Json.parseToJsonElement("""{"what":"x","method":"GET","path":"/api/v1/fs/list","query":[["root","{root}"]],"expect":[
            {"for":["device"],"status":200,"json":{"total":99},"names":["a"],"json_has":["nope"],"body":"x","header":{"ETag":"1"},"json_match":{"total":"^x$"},
             "json_lacks":["path"],"list_has":{"path":["q"]}},{"for":["device"],"status":[404,405]},{"for":["pc"],"status":500}]}""").jsonObject
        assertEquals(9, problems(port, case).size)
    }

    private companion object {
        const val OWN = "0123456789abcdef"
        const val OTHER = "00000000000000ff"
    }
}
