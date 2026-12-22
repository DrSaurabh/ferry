package app.ferry.core.net

/**
 * M202 on the phone/TV servers (plan §2.3): web pages can't use Ferry's servers. Checked after the headers are
 * read and before routing. [headers] have lower-case keys.
 * (1) `Host` must be an IPv4 literal (optional port) or `localhost` — else [Refusal.Host] (DNS rebinding);
 *     a missing Host (HTTP/1.0 tools) is fine: browsers always send one.
 * (2) an `Origin` header, or `Sec-Fetch-Site: cross-site|same-site`, → [Refusal.Origin].
 * (3) H202: an http(s) `Referer` of another host → [Refusal.Origin].
 * Native clients (OkHttp, ExoPlayer, Coil, urllib) send neither; browser navigations send no Origin. No CORS.
 */
object RequestGuard {
    private val HOST_IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d{1,5})?$""")
    private val REFERER_HOST = Regex("""^https?://(?:[^/?#]*@)?([^/?#:]*)""")
    private val HOST_LOCAL = Regex("""^localhost(?::\d{1,5})?$""")

    fun check(headers: Map<String, String>): Refusal? {
        if (!hostOk(headers["host"])) return Refusal.Host
        if (headers.containsKey("origin")) return Refusal.Origin
        val site = headers["sec-fetch-site"]?.trim()?.lowercase()
        if (site == "cross-site" || site == "same-site") return Refusal.Origin
        if (foreignReferer(headers["referer"], headers["host"])) return Refusal.Origin
        return null
    }

    /**
     * H202: a web page of another host asked (a picture request carries no `Origin`). Only http(s) addresses are judged:
     * no `Referer` (a typed address, Downloader, a QR code), an app's (`android-app:`) or Ferry's own page pass.
     */
    private fun foreignReferer(referer: String?, host: String?): Boolean {
        val m = REFERER_HOST.find(referer?.trim()?.lowercase() ?: return false) ?: return false
        return m.groupValues[1] != host?.trim()?.lowercase()?.substringBefore(':')
    }

    fun hostOk(host: String?): Boolean {
        if (host == null) return true
        val h = host.trim().lowercase()
        HOST_IPV4.matchEntire(h)?.let { m -> return m.groupValues.drop(1).all { it.toInt() <= 255 } }
        return HOST_LOCAL.matches(h)
    }
}
