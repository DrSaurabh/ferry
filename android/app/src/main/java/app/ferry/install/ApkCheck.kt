package app.ferry.install

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import app.ferry.AppGraph
import java.io.File
import java.security.MessageDigest

/** What [ApkCheck] says about an APK file (S4, design §7.4, M214). */
sealed interface ApkVerdict {
    /** Ferry's own package, signed like the running Ferry, not older than it: may go to the installer. */
    data class Ok(val versionCode: Long) : ApkVerdict

    /** Readable, but not a Ferry update: [reason] = `package` | `signer` | `older`. */
    data class NotFerry(val reason: String) : ApkVerdict

    /** Not an APK the system can read, or its signature can't be read (M214: refused). */
    object Unreadable : ApkVerdict
}

/** The facts read from an APK archive (or the installed app): package, version code, SHA-256 of each signer cert. */
data class ApkFacts(val packageName: String, val versionCode: Long, val signers: Set<String>)

/**
 * S4 (design §7.4, M214): before an APK is handed to the system installer — the app update from the PC, an APK from
 * the PC's outbox on the phone or the TV — it must be Ferry's own: package `app.ferry`, the same signing certificate
 * (SHA-256) as the running app, and a version code not older than the installed one. Anything else: "This isn't a
 * Ferry update — not installed" and a `update.apk` line. The check reads the same file the installer then gets.
 *
 * Signatures (M214): API 28+ `getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)`; if `signingInfo` is null,
 * `GET_SIGNATURES` (works on archives on every API level); if both are empty → refused as unreadable.
 * B230: an equal version code is accepted (a reinstall of the same Ferry; the system installer allows it), only an
 * older one is refused — the design's "versionCode > installed" would refuse the same-version APKs every 2.1 CI
 * install test hands to the installer, for no safety gain (same package, same key).
 */
object ApkCheck {
    /** The pure rule ([ApkCheckTest]); [apk] null = unreadable. */
    fun decide(apk: ApkFacts?, ownPackage: String, ownSigners: Set<String>, installedCode: Long): ApkVerdict = when {
        apk == null || apk.signers.isEmpty() || ownSigners.isEmpty() -> ApkVerdict.Unreadable
        apk.packageName != ownPackage -> ApkVerdict.NotFerry("package")
        apk.signers != ownSigners -> ApkVerdict.NotFerry("signer")
        apk.versionCode < installedCode -> ApkVerdict.NotFerry("older")
        else -> ApkVerdict.Ok(apk.versionCode)
    }

    /**
     * Checks [apk] against the running app and writes the `update.apk` line. [installedCode] is the installed
     * version code (tests pass a higher one to see the downgrade refusal on a real archive).
     */
    fun check(ctx: Context, apk: File, installedCode: Long? = null): ApkVerdict {
        val facts = try {
            read(ctx, apk)
        } catch (e: Exception) {
            AppGraph.log("install", "apk check: can't read ${apk.name}: $e")
            null
        }
        val own = own(ctx)
        val verdict = decide(facts, ctx.packageName, own?.signers.orEmpty(), installedCode ?: own?.versionCode ?: Long.MAX_VALUE)
        val signature = when {
            facts == null || facts.signers.isEmpty() -> "unreadable"
            facts.signers == own?.signers -> "ok"
            else -> "mismatch"
        }
        val fields = listOf(
            "signature" to signature, "version" to facts?.versionCode,
            "result" to if (verdict is ApkVerdict.Ok) "ok" else "refused",
            "why" to (verdict as? ApkVerdict.NotFerry)?.reason, "api" to Build.VERSION.SDK_INT,
        ).filter { it.second != null }
        AppGraph.event("update.apk", *fields.toTypedArray())
        AppGraph.log("install", "apk check ${apk.name}: $verdict (package ${facts?.packageName}, signature $signature)")
        return verdict
    }

    /** Package, version and signer digests of an APK archive; null when the system can't read it. */
    fun read(ctx: Context, apk: File): ApkFacts? {
        val pm = ctx.packageManager
        var info: PackageInfo? = null
        var signers: List<Signature> = emptyList()
        if (Build.VERSION.SDK_INT >= 28) {
            info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            signers = info?.signingInfo?.apkContentsSigners?.toList().orEmpty()
        }
        if (signers.isEmpty()) {
            val old = legacyArchive(pm, apk.path)
            if (old != null) {
                if (info == null) info = old
                signers = legacySigners(old)
            }
        }
        val i = info ?: return null
        return ApkFacts(i.packageName.orEmpty(), code(i), signers.map { sha256(it.toByteArray()) }.toSet())
    }

    /** The running app's facts (same reading rules as the archive). */
    fun own(ctx: Context): ApkFacts? = try {
        val pm = ctx.packageManager
        var signers: List<Signature> = emptyList()
        var info: PackageInfo? = null
        if (Build.VERSION.SDK_INT >= 28) {
            info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            signers = info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        }
        if (signers.isEmpty()) {
            val old = legacyInstalled(pm, ctx.packageName)
            if (info == null) info = old
            signers = legacySigners(old)
        }
        ApkFacts(ctx.packageName, code(info!!), signers.map { sha256(it.toByteArray()) }.toSet())
    } catch (e: Exception) {
        AppGraph.log("install", "apk check: own signature unreadable: $e")
        null
    }

    @Suppress("DEPRECATION")
    private fun legacyArchive(pm: PackageManager, path: String): PackageInfo? =
        pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun legacyInstalled(pm: PackageManager, pkg: String): PackageInfo =
        pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun legacySigners(i: PackageInfo): List<Signature> = i.signatures?.toList().orEmpty()

    @Suppress("DEPRECATION")
    private fun code(i: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
