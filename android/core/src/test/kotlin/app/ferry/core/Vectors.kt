package app.ferry.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/** `testdata/v2.3/`, shared with the Python tests (CP309). */
object Vectors {
    fun read(name: String): JsonObject =
        Json.parseToJsonElement(File(checkNotNull(System.getProperty("ferry.testdata")), "v2.3/$name").readText(Charsets.UTF_8)).jsonObject
}
