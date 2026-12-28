package app.ferry.ui.phone.preview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.reader.WebPage
import app.ferry.ui.reader.PagedWebView
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList

/** Test evidence: the web page on the phone's screen and every address its view asked for, with the answer. */
object WebProbe {
    @Volatile var web: WebView? = null
    val asked = CopyOnWriteArrayList<Pair<String, Int>>()
    /** Where a tapped link, or the page itself, wanted to go. */
    val refused = CopyOnWriteArrayList<String>()
}

/** One web page from the cache, made ready by [WebPage]; on the main thread but [answer]. */
class WebDoc(private val page: ByteArray) {
    var shown by mutableStateOf(false)
        private set
    /** Why it isn't on show (message resource). */
    var failed by mutableStateOf<Int?>(null)
        private set

    fun cantShow(reason: String) {
        if (failed != null) return
        AppGraph.event("preview", "event" to "failed", "kind" to "web", "reason" to reason)
        shown = false
        failed = R.string.reader_cant_show
    }

    /** The page itself under its made-up address, an empty 404 for everything else (any thread). */
    private fun answer(url: String): WebResourceResponse {
        val own = url == ADDRESS
        WebProbe.asked += url to if (own) 200 else 404
        val body = ByteArrayInputStream(if (own) page else ByteArray(0))
        return WebResourceResponse(if (own) "text/html" else "text/plain", "utf-8", if (own) 200 else 404, if (own) "OK" else "Not Found", HEADERS, body)
    }

    /** The reader's locked view (no script, no files, no network), only with normal scrolling, zoom and white paper. */
    @SuppressLint("ClickableViewAccessibility")
    fun view(c: Context): WebView = PagedWebView(c).apply {
        lock(100)
        // "As high as its content" (what Compose gives otherwise) makes a WebView count the height of the screen as 0 (`vh`, `height: 100%`).
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        with(settings) {
            useWideViewPort = false // as wide as the phone: a page that says nothing about phones would else be laid out 980 wide, its text half as large
            loadWithOverviewMode = true // what is wider all the same is made to fit
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        isVerticalScrollBarEnabled = true
        setBackgroundColor(Color.WHITE) // what pages expect behind them
        isHapticFeedbackEnabled = false
        setOnLongClickListener { true } // no menu that searches the web for a word
        webViewClient = client
        WebProbe.asked.clear()
        WebProbe.refused.clear()
        WebProbe.web = this
        loadUrl(ADDRESS)
    }

    private val client = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse = answer(request.url.toString())

        /** A tapped link, or a page that wants to go on by itself: nothing happens. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            WebProbe.refused += request.url.toString()
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (failed == null) shown = true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { // too much for this phone: no crash
            cantShow("renderer_gone")
            return true
        }
    }

    companion object {
        const val ADDRESS = "https://page.ferry.invalid/"
        private val HEADERS = mapOf("Content-Security-Policy" to WebPage.POLICY, "X-DNS-Prefetch-Control" to "off", "Referrer-Policy" to "no-referrer", "Cache-Control" to "no-store")
    }
}

/**
 * 2.3 Ph59 (D3, design §9, H236): a saved web page on the phone: only the page itself, without scripts and internet, and a line
 * that says so. It scrolls and zooms as usual; its links do nothing.
 */
@Composable
fun WebPreview(doc: WebDoc, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.web_plain), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("web-line"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AndroidView(
            factory = { c ->
                try {
                    doc.view(c)
                } catch (e: Exception) { // the phone has no WebView, or it is being updated just now
                    AppGraph.log("reader", "no WebView: $e")
                    View(c).also { v -> v.post { doc.cantShow("no_webview") } }
                }
            },
            onRelease = { v ->
                if (v is WebView) {
                    if (WebProbe.web === v) WebProbe.web = null
                    v.destroy()
                }
            },
            modifier = Modifier.fillMaxSize().clipToBounds().testTag("web-page"),
        )
    }
}
