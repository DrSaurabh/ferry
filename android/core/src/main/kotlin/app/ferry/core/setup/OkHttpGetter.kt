package app.ferry.core.setup

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** [HttpGetter] on OkHttp (redirects followed; [Got.finalUrl] = where they ended). Blocking: call on an IO thread. */
class OkHttpGetter(private val client: OkHttpClient) : HttpGetter {
    override fun get(url: String, accept: String): Got {
        val req = try {
            Request.Builder().url(url).header("Accept", accept).get().build()
        } catch (e: IllegalArgumentException) {
            throw IOException("bad url", e)
        }
        val resp = client.newCall(req).execute()
        val body = resp.body
        if (body == null) {
            resp.close()
            throw IOException("no body")
        }
        return Got(resp.code, resp.request.url.toString(), body.byteStream(), body.contentLength()) { resp.header(it) }
    }
}
