package app.ferry.setup

import android.content.Context
import android.net.ConnectivityManager
import app.ferry.AppGraph
import app.ferry.core.setup.OkHttpGetter
import app.ferry.core.setup.PcZipFetch
import app.ferry.core.setup.PcZipStore
import app.ferry.core.setup.SetupServer
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.TimeUnit

/**
 * Ph32 (M1, M225, design §6.5): the app side of the phone's setup server (More › Set up another device calls
 * [start] when it shows and [stop] when it leaves, rule 8).
 * Blocking calls: run [start], [getPcZipFromGitHub] and [getPcZipFromPc] on an IO thread.
 */
object SetupHost {
    @Volatile private var server: SetupServer? = null
    @Volatile var port: Int = 0
        private set

    /** True only while the setup screen is shown: a [start] that runs after the screen left starts nothing. */
    @Volatile var wanted: Boolean = false

    fun store(ctx: Context) = PcZipStore(File(ctx.filesDir, "setup").apply { mkdirs() })

    /** The installed APK, or null when the install is split (M225: nothing broken is served). */
    fun ownApk(ctx: Context): File? {
        val ai = ctx.applicationInfo
        if (!ai.splitSourceDirs.isNullOrEmpty()) return null
        return File(ai.sourceDir).takeIf { it.isFile }
    }

    /** Starts the server (S1 home-network rule, M202 guard); the bound port, or null when it could not start. */
    @Synchronized
    fun start(ctx: Context): Int? {
        stop()
        if (!wanted) return null
        val home = AppGraph.homeNetworks
        val srv = SetupServer(
            ownApk(ctx), store(ctx).servable(),
            portFallback = 9, // a phone cast may hold 8767 (CastFileServer): the screen shows the bound port (B393)
            log = { AppGraph.log("setup", it) },
            peerFilter = home::decide, onRefused = home.refusedBy("setup"),
            onServed = { path, result -> AppGraph.event("setup.server", "event" to "get", "served" to path, "result" to result) },
        )
        home.acquire()
        return try {
            srv.start().also { p ->
                server = srv
                port = p
                AppGraph.event("setup.server", "event" to "start", "port" to p)
            }
        } catch (e: IOException) {
            home.release()
            AppGraph.log("setup", "setup server could not start: $e")
            null
        }
    }

    @Synchronized
    fun stop() {
        val s = server ?: return
        server = null
        port = 0
        s.close()
        AppGraph.homeNetworks.release()
        AppGraph.event("setup.server", "event" to "stop")
    }

    /** The phone's own home-network IPv4 address (for "type 192.168.1.23:8767"), or null. */
    fun ownAddress(ctx: Context): String? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val nets = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
        for (n in nets) {
            val lp = try { cm.getLinkProperties(n) } catch (e: RuntimeException) { null } ?: continue
            for (la in lp.linkAddresses) {
                val a = la.address as? Inet4Address ?: continue
                if (a.isSiteLocalAddress) return a.hostAddress
            }
        }
        return null
    }

    /**
     * No PC known: the latest public release (one GET of the zip, digest checked; CP241). A plain client: no Ferry
     * headers (device name, id) go to GitHub.
     */
    fun getPcZipFromGitHub(ctx: Context): PcZipFetch.Result {
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        return PcZipFetch.fromGitHub(OkHttpGetter(client), store(ctx)).also { log(it, "github") }
    }

    /** The connected PC's own zip (`/api/v1/pc-bundle`, B270). */
    fun getPcZipFromPc(ctx: Context, pcBase: String): PcZipFetch.Result =
        PcZipFetch.fromPc(OkHttpGetter(AppGraph.httpClient()), "$pcBase/api/v1/pc-bundle", store(ctx)).also { log(it, "pc") }

    private fun log(r: PcZipFetch.Result, from: String) = when (r) {
        is PcZipFetch.Result.Ok -> AppGraph.event("setup.server", "event" to "pc_zip", "result" to "ok", "from" to from, "size" to r.file.length())
        is PcZipFetch.Result.Failed -> AppGraph.event("setup.server", "event" to "pc_zip", "result" to r.why, "from" to from)
    }
}
