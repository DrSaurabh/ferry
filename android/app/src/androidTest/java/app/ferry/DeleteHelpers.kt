package app.ferry

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.core.HostPort
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.core.upload.UploadTarget
import app.ferry.delete.DeleteFlow
import app.ferry.delete.DeleteFlow.Step
import app.ferry.media.MediaPick
import app.ferry.media.Prepared
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.send.Run
import app.ferry.send.RunState
import kotlinx.coroutines.runBlocking

/** 2.3 Ph52: steps of the delete tests. PC-X is `android/ci/delete_pc.py`, which changes its files when the test says so ([pc]). */
object DeleteHelpers {
    val pcX: HostPort get() = HostPort.parse(Probe.arg("pcX", "10.0.2.2:18776"))!!
    private val ctx get() = Probe.context
    private val cr get() = ctx.contentResolver
    val flow: DeleteFlow get() = AppGraph.deletes

    class Photo(val id: Long, val name: String, val uri: Uri, val modifiedS: Long, val size: Long)

    /** An order to PC-X (`slow:3`, `change:a.png`, `off` …). */
    fun pc(order: String): String = Probe.http.newCall(okhttp3.Request.Builder().url("http://$pcX/api/v1/fs/hash?ci=$order").build()).execute().use {
        check(it.code == 200) { "$order: ${it.code}" }
        it.body!!.string()
    }

    /** The photos of Pictures/[folder] as the gallery shows them now, by name. */
    fun photos(folder: String): List<Photo> {
        val out = ArrayList<Photo>()
        cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id", "_display_name", "date_modified", "_size"), "relative_path = ?", arrayOf("Pictures/$folder/"), "_display_name")!!.use { c ->
            while (c.moveToNext()) out += Photo(c.getLong(0), c.getString(1), ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getLong(2), c.getLong(3))
        }
        return out
    }

    fun waitPhotos(folder: String, n: Int): List<Photo> {
        SendHelpers.waitUntil("$n photos in $folder", 120_000) { photos(folder).size >= n }
        return photos(folder)
    }

    /** Which of [p] are in Android's trash: asked here on its own, not through Ferry's code. */
    fun inTrash(p: List<Photo>): Set<Long> {
        val all = HashSet<Long>()
        cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }, null)!!.use { c -> while (c.moveToNext()) all += c.getLong(0) }
        return p.map { it.id }.filter { it in all }.toSet()
    }

    /** Another app writes other bytes into [p] (the shell, by path), as an editor would. */
    fun edit(p: Photo, with: Photo, folder: String) { SendHelpers.shell("cp /sdcard/Pictures/$folder/${with.name} /sdcard/Pictures/$folder/${p.name}") }

    /** Ferry with PC-X as its PC, on the Transfer screen. */
    fun open(): ActivityScenario<MainActivity> {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        AppGraph.prefs.manual = pcX
        // the sends of the tests before this one keep their cards, with a delete button of their own each: away with them
        AppGraph.transfers.runs.value.forEach { AppGraph.transfers.done(it.id); flow.forget(it.id) }
        AppGraph.debugPeers = listOf(pcX) // still found when another PC is chosen
        return LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).also { SendHelpers.waitConnected() }
    }

    fun prepare(p: List<Photo>): Prepared = runBlocking { SendCoordinator.prepare(ctx, SendRequest.Picks(p.map { MediaPick(it.id, false) })) }

    /** Sends as the Send button does, to [target], and waits for the end; the send of this call. */
    fun send(sc: ActivityScenario<MainActivity>, p: Prepared, target: UploadTarget = AppGraph.pcTarget(), timeoutMs: Long = 60_000): Run {
        check(p.needsLocationChoice.isEmpty()) { "the test phone lets Ferry read the originals" }
        val before = AppGraph.transfers.runs.value.map { it.id }.toSet()
        sc.onActivity { SendCoordinator.start(it, p, target = target) }
        fun mine() = AppGraph.transfers.runs.value.firstOrNull { it.id !in before }
        SendHelpers.waitUntil("${p.items.size} sent", timeoutMs) { mine()?.let { it.state == RunState.Finished && it.engine?.phase == Phase.Finished } == true }
        return mine()!!.also { r ->
            val rows = r.engine!!.items
            Probe.record("delete_send", "${rows.size} rows ${rows.groupingBy { it.status.javaClass.simpleName }.eachCount()}")
            check(rows.all { it.status is ItemStatus.Saved || it.status is ItemStatus.AlreadyOnPc }) { rows.map { it.status } }
        }
    }

    val step: Step? get() = flow.active.value?.step

    private fun tap(text: String, done: () -> Boolean) = SendHelpers.tapUntil(text, By.text(text), UiSelector().text(text), done)

    val button: String get() = ctx.getString(R.string.delete_button)

    fun tapDelete() = tap(button) { flow.active.value != null }

    fun waitReady(ready: Int, timeoutMs: Long = 60_000): Step.Ready {
        SendHelpers.waitUntil("the numbers", timeoutMs) { step is Step.Ready }
        val s = step as Step.Ready
        Probe.record("delete_ready", s)
        check(s.ready == ready) { "$s, not $ready" }
        SendHelpers.waitText(ctx.resources.getQuantityString(R.plurals.delete_can, ready, ready))
        return s
    }

    fun tapMove(n: Int) = tap(ctx.getString(R.string.delete_move, n)) { step !is Step.Ready }

    /** Android's own question is on the screen; Ferry can't press its buttons, the test (as the user's finger) does. */
    fun question(timeoutMs: Long = 60_000, shot: String? = null): String {
        val yes = By.res("android:id/button1")
        SendHelpers.waitUntil("Android's question", timeoutMs) { SendHelpers.hasFresh(yes) }
        Thread.sleep(1_200)
        val b = SendHelpers.device.findObject(yes)
        val pkg = b.applicationPackage
        check(pkg != ctx.packageName) { "the question is Android's, not Ferry's" }
        val said = SendHelpers.device.findObjects(By.pkg(pkg)).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotBlank() }.distinct().joinToString(" | ")
        Probe.record("delete_question", "$pkg: $said")
        if (shot != null) Shots.take(shot)
        return said
    }

    fun answer(allow: Boolean) {
        SendHelpers.clearNodeCache()
        SendHelpers.device.findObject(By.res(if (allow) "android:id/button1" else "android:id/button2")).click()
        // gone before the next look, or the next question would be taken for this one
        SendHelpers.waitUntil("the question is answered", 60_000) { !SendHelpers.hasFresh(By.res("android:id/button1")) || (step as? Step.Asking)?.question?.shown == false }
    }

    fun waitOver(run: Run, timeoutMs: Long = 60_000): DeleteFlow.Outcome {
        SendHelpers.waitUntil("the end of it", timeoutMs) { flow.active.value == null }
        return checkNotNull(flow.outcomes.value[run.id]) { "no outcome" }
            .also { Probe.record("delete_outcome", "${it.why} moved=${it.moved} stays=${it.stays} back=${it.back} counted=${it.counted}") }
    }

    fun tapUndo(sc: ActivityScenario<MainActivity>) = tap(ctx.getString(R.string.undo)) { flow.active.value != null }

    /** Is there a view that keeps the screen on? */
    fun keepsScreenOn(sc: ActivityScenario<MainActivity>): Boolean {
        var on = false
        fun look(v: android.view.View) {
            if (v.keepScreenOn) on = true
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i))
        }
        sc.onActivity { look(it.window.decorView) }
        return on
    }

    fun tidy() {
        flow.cancel()
        AppGraph.debugPeers = emptyList()
        if (Build.VERSION.SDK_INT >= 30) runCatching { SendHelpers.device.findObject(By.res("android:id/button2"))?.click() }
    }
}
