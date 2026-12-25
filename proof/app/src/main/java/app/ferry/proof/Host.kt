@file:Suppress("DEPRECATION")
package app.ferry.proof

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

fun proof(s: String) { Log.i("PROOF", s) }

class HostActivity : Activity() {
    lateinit var root: FrameLayout
    val results = LinkedBlockingQueue<Int>()
    val life = CopyOnWriteArrayList<String>()
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = FrameLayout(this)
        root.setBackgroundColor(0xFF0E1116.toInt())
        setContentView(root)
        root.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private fun l(s: String) { life += "$s@${SystemClock.uptimeMillis()}" }
    override fun onPause() { l("pause"); super.onPause() }
    override fun onStop() { l("stop"); super.onStop() }
    override fun onStart() { super.onStart(); l("start") }
    override fun onResume() { super.onResume(); l("resume") }
    @Deprecated("x") override fun onActivityResult(rq: Int, rc: Int, d: Intent?) { l("result$rc"); results += rc }
}

/** The subclass of design 8.2: opens the protected scroll range. */
class PagedWeb(c: Context) : WebView(c) {
    val rangeX get() = computeHorizontalScrollRange()
    val extentX get() = computeHorizontalScrollExtent()
    val rangeY get() = computeVerticalScrollRange()
}
