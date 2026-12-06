package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ferry.install.ApkCheck
import app.ferry.install.ApkVerdict
import app.ferry.probe.Probe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/**
 * Ph21c (S4, design §7.4, M214): the APK check on real archives, on API 34 (phone suite), API 25 (TV mode, Fire OS 6
 * level) and from Ph21d API 28 (`tv28`, CP208). Fixtures, all copied into Ferry's own cache first (as a download):
 * - Ferry itself (this debug APK) → Ok; with a higher "installed" code → refused `older` (downgrade);
 * - the instrumentation APK (`app.ferry.test`, same debug key) → refused `package`, and its signer reads EQUAL to
 *   Ferry's (the reading itself tells signers apart only by the key);
 * - a system APK (other signer, other package) → refused, signer digest differs, `update.apk signature=mismatch`;
 * - corrupt: random bytes → unreadable; Ferry's APK with a flipped byte, and cut in half → never Ok.
 * Same package with another key is the JVM `ApkCheckTest` (no second key on the device; B231).
 */
@RunWith(AndroidJUnit4::class)
class ApkSignatureTest {
    private val ctx get() = Probe.context
    private val dir get() = File(ctx.cacheDir, "apk-fixtures").apply { mkdirs() }

    private fun copy(from: File, name: String): File = File(dir, name).also { from.copyTo(it, overwrite = true) }

    private val ownApk get() = copy(File(ctx.applicationInfo.sourceDir), "ferry.apk")

    @Test
    fun ferrysOwnApkIsOk() {
        val v = ApkCheck.check(ctx, ownApk)
        Probe.record("apk_own", "$v api=${android.os.Build.VERSION.SDK_INT}")
        assertEquals(ApkVerdict.Ok(BuildConfig.VERSION_CODE.toLong()), v)
        assertTrue(AppGraph.events.snapshot().any { it.contains(" update.apk signature=ok") })
    }

    @Test
    fun anOlderFerryIsRefused() {
        val v = ApkCheck.check(ctx, ownApk, installedCode = BuildConfig.VERSION_CODE.toLong() + 1)
        Probe.record("apk_downgrade", v)
        assertEquals(ApkVerdict.NotFerry("older"), v)
    }

    @Test
    fun anotherPackageWithFerrysKeyIsRefused() {
        val testApk = copy(File(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir), "test.apk")
        val facts = ApkCheck.read(ctx, testApk)
        val own = ApkCheck.own(ctx)
        Probe.record("apk_other_package", "facts=$facts own=$own")
        assertNotNull(facts)
        assertEquals("app.ferry.test", facts!!.packageName)
        assertEquals("same debug key read from the archive and the installed app", own!!.signers, facts.signers)
        assertEquals(ApkVerdict.NotFerry("package"), ApkCheck.check(ctx, testApk))
    }

    @Test
    fun anApkWithAnotherSignerIsRefused() {
        val system = systemApk()
        Probe.record("apk_other_signer_source", system?.path)
        assertNotNull("a readable system APK on this image", system)
        val apk = copy(system!!, "system.apk")
        val facts = ApkCheck.read(ctx, apk)!!
        val own = ApkCheck.own(ctx)!!
        Probe.record("apk_other_signer", "facts=$facts own=$own")
        assertTrue(facts.signers.isNotEmpty())
        assertNotEquals(own.signers, facts.signers)
        val v = ApkCheck.check(ctx, apk)
        assertTrue("refused: $v", v is ApkVerdict.NotFerry)
        assertTrue(AppGraph.events.snapshot().any { it.contains(" update.apk signature=mismatch") })
    }

    @Test
    fun corruptFilesAreNeverOk() {
        val junk = File(dir, "junk.apk").apply { writeBytes(Random(5).nextBytes(200_000)) }
        val vJunk = ApkCheck.check(ctx, junk)
        Probe.record("apk_junk", vJunk)
        assertEquals(ApkVerdict.Unreadable, vJunk)
        assertTrue(AppGraph.events.snapshot().any { it.contains(" update.apk signature=unreadable") })

        val flipped = ownApk.also { f ->
            RandomAccessFile(f, "rw").use { r ->
                val at = r.length() / 3
                r.seek(at)
                val b = r.read()
                r.seek(at)
                r.write(b xor 0xFF)
            }
        }
        val vFlip = ApkCheck.check(ctx, flipped)
        Probe.record("apk_flipped", vFlip)
        assertTrue("a damaged Ferry APK is not Ok: $vFlip", vFlip !is ApkVerdict.Ok)

        val half = ownApk.also { f -> RandomAccessFile(f, "rw").use { it.setLength(it.length() / 2) } }
        val vHalf = ApkCheck.check(ctx, half)
        Probe.record("apk_half", vHalf)
        assertTrue("half a Ferry APK is not Ok: $vHalf", vHalf !is ApkVerdict.Ok)
    }

    /** A system APK the app can read (framework-res first, then /system/app, /system/priv-app). */
    private fun systemApk(): File? {
        val candidates = sequenceOf(File("/system/framework/framework-res.apk")) +
            sequenceOf("/system/app", "/system/priv-app").flatMap { root ->
                (File(root).listFiles()?.asSequence() ?: emptySequence()).sortedBy { it.name }
                    .flatMap { d -> (d.listFiles()?.asSequence() ?: emptySequence()).filter { it.name.endsWith(".apk") } }
            }
        return candidates.filter { it.canRead() }.take(25).firstOrNull { f ->
            runCatching { ApkCheck.read(ctx, f)?.signers?.isNotEmpty() == true }.getOrDefault(false)
        }
    }
}
