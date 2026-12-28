package app.ferry.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView

/** 2.3 Ph55 (D§8.2, B620): the locked WebView that is exactly the text area; opens the protected scroll range. */
@SuppressLint("ViewConstructor")
class PagedWebView(c: Context) : WebView(c) {
    val rangeX: Int get() = computeHorizontalScrollRange()

    private var destroyed = false

    /** Once only: the reader and the screen both let go of it. */
    override fun destroy() {
        if (destroyed) return
        destroyed = true
        super.destroy()
    }

    /** Called with every new size but 0 × 0. */
    var onSized: ((Int, Int) -> Unit)? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0) onSized?.invoke(w, h)
    }

    /** JavaScript, files and network off (as in 2.2, D§8.2 "Safety"); no focus, no scroll bars. */
    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun lock(zoom: Int) {
        with(settings) {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            setGeolocationEnabled(false)
            domStorageEnabled = false
            saveFormData = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = zoom
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false // it may ask Google about an address; ours are made up
        }
        isFocusable = false
        isFocusableInTouchMode = false
        setBackgroundColor(app.ferry.ui.theme.FerryPalette.background.toInt()) // design §5.5 reader background
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }
}

/** The WebView settings as the reader set them (EpubReaderTest asserts them). */
data class BookSettingsSnapshot(
    val js: Boolean, val fileAccess: Boolean, val contentAccess: Boolean, val fileFromFile: Boolean, val universal: Boolean,
    val blockNetwork: Boolean, val domStorage: Boolean, val multipleWindows: Boolean, val mixedContent: Int, val focusable: Boolean,
) {
    companion object {
        @Suppress("DEPRECATION")
        fun of(s: WebSettings, focusable: Boolean) = BookSettingsSnapshot(
            s.javaScriptEnabled, s.allowFileAccess, s.allowContentAccess, s.allowFileAccessFromFileURLs, s.allowUniversalAccessFromFileURLs,
            s.blockNetworkLoads, s.domStorageEnabled, s.supportMultipleWindows(), s.mixedContentMode, focusable,
        )
    }
}
