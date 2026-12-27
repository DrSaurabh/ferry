package app.ferry.share

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import app.ferry.AppGraph
import app.ferry.core.fs.FsSource
import app.ferry.ui.common.PermissionPlanner

/**
 * 2.3 (design §3.4): may Ferry read all of the phone's Downloads for other devices? Android 11 and newer: only with "All files
 * access"; Android 10: never; before that with the storage permission. Asked anew every time: it can be taken back while
 * Ferry runs.
 */
object DownloadsAccess {
    /** Android has a page where it can be allowed. */
    fun canAsk(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 30

    fun full(ctx: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT == 29 -> false
        else -> granted(ctx, PermissionPlanner.READ_EXTERNAL_STORAGE)
    }

    private fun mayLocate(ctx: Context) = Build.VERSION.SDK_INT < 29 || granted(ctx, PermissionPlanner.ACCESS_MEDIA_LOCATION)

    private fun granted(ctx: Context, permission: String) = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun note(ctx: Context): String? = note(Build.VERSION.SDK_INT, full(ctx), mayLocate(ctx))

    /** Plan §2.1: what the looking device is told, the first that applies. Pure (`DownloadsNoteTest`). */
    fun note(sdk: Int, full: Boolean, mayLocate: Boolean): String? = when {
        !full && sdk < 29 -> "no_access"
        !full -> "own_files_only"
        !mayLocate -> "no_location"
        else -> null
    }

    /** One note for the list of places: the first of plan §2.1's order that applies to any of them. */
    fun first(vararg notes: String?): String? = listOf("no_access", "partial", "own_files_only", "no_location").firstOrNull { it in notes }

    fun source(ctx: Context): FsSource {
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT == 29) DownloadsMediaSource(ctx, { note(ctx) }, { mayLocate(ctx) })
        else DownloadsSource(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)) { note(ctx) }
    }

    /** Android's page "All files access" for Ferry; the list of all apps if a phone has only that; false = neither. */
    fun openPage(ctx: Context): Boolean {
        if (!canAsk()) return false
        for (i in listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )) try {
            ctx.startActivity(i)
            return true
        } catch (e: Exception) {
            AppGraph.log("perm", "all files page: $e")
        }
        return false
    }
}
