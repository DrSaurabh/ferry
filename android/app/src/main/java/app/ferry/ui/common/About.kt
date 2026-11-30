package app.ferry.ui.common

import android.content.Context
import app.ferry.BuildConfig
import app.ferry.R

/** About (A2, M25-C8): one string with the running version + the third-party notices of `res/raw/notices.txt`. */
object About {
    fun text(ctx: Context): String = ctx.getString(R.string.about_text, BuildConfig.VERSION_NAME)

    fun notices(ctx: Context): String = try {
        ctx.resources.openRawResource(R.raw.notices).bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    } catch (e: Exception) {
        ""
    }
}
