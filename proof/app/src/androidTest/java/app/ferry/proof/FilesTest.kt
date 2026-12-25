@file:Suppress("DEPRECATION")
package app.ferry.proof

import android.content.*
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class FilesTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private val cr get() = ctx.contentResolver
    private val api = Build.VERSION.SDK_INT
    private val args = InstrumentationRegistry.getArguments()
    private val old = 1551789296000L // 2019-03-05

    private fun row(u: Uri): String = try { cr.query(u, arrayOf("date_modified", "datetaken", "_data", "_display_name"), null, null, null)!!.use {
        if (!it.moveToFirst()) "no row" else "row ${it.getLong(0)}${ok(it.getLong(0) * 1000)} taken ${it.getLong(1)} name ${it.getString(3)}" } } catch (e: Exception) { "row: $e" }
    private fun ok(ms: Long) = if (ms / 1000 == old / 1000) "=OK" else "=NO"
    private fun data(u: Uri) = cr.query(u, arrayOf("_data"), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    private fun file(p: String?) = p?.let { val m = File(it).lastModified(); "file ${m / 1000}${ok(m)}" } ?: "no path"
    private fun scan(p: String): Uri? { val l = CountDownLatch(1); var r: Uri? = null
        MediaScannerConnection.scanFile(ctx, arrayOf(p), null) { _, u -> r = u; l.countDown() }; l.await(20, TimeUnit.SECONDS); return r }

    @Test fun date() {
        if (api < 29) return dateOld()
        val places = listOf(
            Triple("Pictures/Proof", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "photo.jpg" to "image/jpeg"),
            Triple("Movies/Proof", MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "film.mp4" to "video/mp4"),
            Triple("Download/Proof", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "paper.pdf" to "application/pdf"),
            Triple("Download/Proof", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "pic.jpg" to "image/jpeg"))
        for ((path, coll, f) in places) for (how in listOf("before", "after", "values", "fd", "none")) try {
            val name = "$how-${f.first}"
            val u = cr.insert(coll, ContentValues().apply { put("_display_name", name); put("mime_type", f.second); put("relative_path", path); put("is_pending", 1)
                if (how == "values") { put("date_modified", old / 1000); put("datetaken", old) } })!!
            val sb = StringBuilder()
            cr.openFileDescriptor(u, "w")!!.use { p -> ParcelFileDescriptor.AutoCloseOutputStream(p.dup()).use { o ->
                ins.context.assets.open(if (f.second == "image/jpeg") "photo.jpg" else if (f.second == "video/mp4") "film.mp4" else "paper.pdf").use { it.copyTo(o) }; o.fd.sync() }
                if (how == "fd") sb.append("set via /proc/self/fd ${File("/proc/self/fd/${p.fd}").setLastModified(old)}; ") }
            val p0 = data(u)
            if (how == "before") sb.append("set ${File(p0!!).setLastModified(old)}; ")
            sb.append("pending: ${file(p0)} ${row(u)}; ")
            val v = ContentValues().apply { put("is_pending", 0); if (how == "values") put("date_modified", old / 1000) }
            sb.append("publish ${cr.update(u, v, null, null)}: "); val p1 = data(u); sb.append("${file(p1)} ${row(u)}; ")
            if (how == "after") { sb.append("set ${File(p1!!).setLastModified(old)}: ${file(p1)} ${row(u)}; ") }
            Thread.sleep(2500); sb.append("after 2.5 s: ${file(p1)} ${row(u)}; ")
            val su = p1?.let { scan(it) }; sb.append("rescan ${su != null}: ${file(p1)} ${row(u)}")
            proof("P2|$api|$path ${f.first}|$how|$sb")
        } catch (e: Throwable) { proof("P2|$api|$path ${f.first}|$how|EXCEPTION $e") }
    }

    private fun dateOld() {
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ways").apply { mkdirs() }
        for ((what, dir) in listOf("Download" to pub, "own folder on the shared storage" to ctx.getExternalFilesDir(null)!!, "internal" to ctx.filesDir)) try {
            val a = File(dir, "a.bin").apply { writeText("x") }; val b = File(dir, "b.bin").apply { writeText("x") }; val c = File(dir, "c.bin")
            val r1 = a.setLastModified(old)
            val pr = Runtime.getRuntime().exec(arrayOf("touch", "-t", "201903051234.56", b.path)); val r2 = pr.waitFor(); val e2 = pr.errorStream.bufferedReader().readText().trim()
            val pfd = ParcelFileDescriptor.open(c, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE); val r3 = File("/proc/self/fd/${pfd.fd}").setLastModified(old); pfd.close()
            proof("P2|$api|ways in $what|setLastModified $r1 ${a.lastModified()}|touch $r2 '$e2' ${b.lastModified()}|by fd $r3 ${c.lastModified()}")
        } catch (e: Throwable) { proof("P2|$api|ways in $what|EXCEPTION $e") }
        for ((dir, f) in listOf(Environment.DIRECTORY_PICTURES to "photo.jpg", Environment.DIRECTORY_MOVIES to "film.mp4", Environment.DIRECTORY_DOWNLOADS to "paper.pdf")) try {
            val part = File(ctx.getExternalFilesDir(null), "$f.part"); part.outputStream().use { o -> ins.context.assets.open(f).use { it.copyTo(o) }; o.fd.sync() }
            val set = part.setLastModified(old); val d = File(Environment.getExternalStoragePublicDirectory(dir), "Proof2").apply { mkdirs() }; val t = File(d, f)
            val rn = part.renameTo(t); val u = scan(t.path)
            proof("P2|$api|$dir|written and dated in our own folder, then moved|set $set rename $rn: ${file(t.path)} length ${t.length()}; scan: ${u?.let { row(it) }}")
        } catch (e: Throwable) { proof("P2|$api|$dir|own folder then move|EXCEPTION $e") }
        for ((dir, f) in listOf(Environment.DIRECTORY_PICTURES to "photo.jpg", Environment.DIRECTORY_MOVIES to "film.mp4", Environment.DIRECTORY_DOWNLOADS to "paper.pdf")) try {
            val d = File(Environment.getExternalStoragePublicDirectory(dir), "Proof").apply { mkdirs() }
            val part = File(d, "$f.part"); part.outputStream().use { o -> ins.context.assets.open(f).use { it.copyTo(o) }; o.fd.sync() }
            val set = part.setLastModified(old); val t = File(d, f); val rn = part.renameTo(t); val u = scan(t.path)
            proof("P2|$api|$dir|FileSink|set $set rename $rn: ${file(t.path)}; scan $u: ${u?.let { row(it) }}")
        } catch (e: Throwable) { proof("P2|$api|$dir|FileSink|EXCEPTION $e") }
    }

    // ---- 3: trash ----
    private val dev get() = UiDevice.getInstance(ins)
    private fun count(trashed: Int): Int = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "relative_path LIKE 'Pictures/Many%'"); putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trashed) }, null)!!.use { it.count }
    private fun counts() = "visible ${count(MediaStore.MATCH_EXCLUDE)}, in trash ${count(MediaStore.MATCH_ONLY)}"

    private fun ask(act: HostActivity, uris: List<Uri>, trash: Boolean, press: String): String {
        val sb = StringBuilder(); act.results.clear(); act.life.clear()
        val t = SystemClock.uptimeMillis()
        val pi = try { MediaStore.createTrashRequest(cr, uris, trash) } catch (e: Throwable) { return "BUILD FAILED $e" }
        sb.append("built in ${SystemClock.uptimeMillis() - t}ms; ")
        try { act.startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0) } catch (e: Throwable) { return "$sb LAUNCH FAILED $e" }
        val b = dev.wait(Until.findObject(By.res("android:id/button1")), 40000)
        if (b == null) { sb.append("NO QUESTION in 40 s, result ${act.results.poll()}, front ${dev.currentPackageName}; "); shot("noquestion-${uris.size}-$trash"); return sb.toString() }
        Thread.sleep(1200)
        val texts = dev.findObjects(By.pkg(b.applicationPackage)).mapNotNull { it.text }.filter { it.isNotBlank() }.distinct()
        sb.append("question after ${SystemClock.uptimeMillis() - t}ms $texts; "); if (uris.size != 2000) shot("ask-${uris.size}-$trash")
        val t2 = SystemClock.uptimeMillis()
        when (press) { "ok" -> dev.findObject(By.res("android:id/button1")).click(); "no" -> dev.findObject(By.res("android:id/button2")).click(); else -> dev.pressBack() }
        if (press == "back") { val q = act.results.poll(3, TimeUnit.SECONDS); val open = dev.findObject(By.res("android:id/button2"))
            if (q == null && open != null) { open.click(); return "$sb back: the question stays open; then Deny -> result ${act.results.poll(20, TimeUnit.SECONDS)}; ${counts()}" }
            return "$sb back -> result $q; ${counts()}" }
        val r = act.results.poll(120, TimeUnit.SECONDS)
        sb.append("$press -> result $r (${if (r == -1) "OK" else if (r == 0) "CANCELED" else "none"}) after ${SystemClock.uptimeMillis() - t2}ms; ${counts()}; activity ${act.life.map { it.substringBefore('@') }}")
        return sb.toString()
    }
    private fun shot(n: String) { val d = File(ctx.getExternalFilesDir(null), "shots").apply { mkdirs() }; dev.takeScreenshot(File(d, "$api-$n.png"), 0.4f, 90) }

    @Test fun trash() {
        if (api < 30) return
        val act = ins.startActivitySync(Intent(ctx, HostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as HostActivity
        val uris = ArrayList<Uri>(); val owners = HashSet<String?>()
        cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id", "owner_package_name"), "relative_path LIKE 'Pictures/Many%'", null, "_id")!!.use {
            while (it.moveToNext()) { uris += ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)); owners += it.getString(1) } }
        proof("P3|$api|items|${uris.size} owners $owners")
        fun step(n: Int, trash: Boolean, press: String) { val before = if (n == 1) " first item ${row(uris[0])}" else ""
            if (dev.findObject(By.res("android:id/button2")) != null) proof("P3|$api|$n|an old question is still open")
            try { proof("P3|$api|$n|${if (trash) "trash" else "undo"} $press|${ask(act, uris.take(n), trash, press)}$before") } catch (e: Throwable) { proof("P3|$api|$n|trash $trash|EXCEPTION $e") }; Thread.sleep(800) }
        step(1, true, "no"); step(1, true, "back"); step(1, true, "ok"); step(1, false, "ok"); proof("P3|$api|1|after undo|${row(uris[0])}")
        step(1000, true, "back"); step(1000, true, "ok"); step(1000, false, "ok")
        step(2000, true, "ok"); step(2000, false, "ok")
        if (uris.size > 2001) step(uris.size, true, "ok")
        // two groups one after the other, as in design 7
        // one item that is gone already: does the whole group fail?
        try { proof("P3|$api|group with an unknown id|${ask(act, uris.take(3) + ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 99999999L), true, "ok")}") } catch (e: Throwable) { proof("P3|$api|unknown id|EXCEPTION $e") }
    }

    // ---- 4: all files access ----
    @Test fun downloads() {
        val mode = args.getString("mode")
        val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        File(d, "own-$mode.txt").let { try { it.writeText("own") } catch (e: Exception) { proof("P4|$api|$mode|own file by path: $e") } }
        val mgr = if (api >= 30) Environment.isExternalStorageManager().toString() else "n/a"
        val l = d.listFiles()
        proof("P4|$api|$mode|isExternalStorageManager $mgr|canRead ${d.canRead()}|listFiles ${l?.map { it.name }?.sorted()}")
        for (n in listOf("other.pdf", "other.epub", "other.txt", "gps.jpg", "sub/deep.pdf")) { val f = File(d, n)
            val s = try { "read ${f.inputStream().use { it.readBytes().size }} of ${f.length()} bytes" } catch (e: Exception) { "$e" }
            val gps = if (n == "gps.jpg") try { val ll = FloatArray(2); " gps by path ${ExifInterface(f.path).getLatLong(ll)}" } catch (e: Exception) { " gps $e" } else ""
            proof("P4|$api|$mode|$n exists ${f.exists()} $s$gps") }
        if (api >= 30) { val i = Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", Uri.parse("package:${ctx.packageName}"))
            proof("P4|$api|$mode|settings page ${i.resolveActivity(ctx.packageManager)}") }
    }
}
