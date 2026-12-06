package app.ferry

import app.ferry.install.ApkCheck
import app.ferry.install.ApkFacts
import app.ferry.install.ApkVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2 (S4, design §7.4, M214): the rule that decides whether an APK may go to the installer. The reading of real
 * archives (API 25 TV mode, 28, 34) is `ApkSignatureTest` on the emulators.
 */
class ApkCheckTest {
    private val key = setOf("a".repeat(64))
    private val other = setOf("b".repeat(64))
    private fun decide(apk: ApkFacts?, installed: Long = 20190) = ApkCheck.decide(apk, "app.ferry", key, installed)

    @Test fun ferrySignedLikeTheAppAndNewerIsOk() =
        assertEquals(ApkVerdict.Ok(20200), decide(ApkFacts("app.ferry", 20200, key)))

    @Test fun sameVersionIsAReinstallAndOk() = // B230
        assertEquals(ApkVerdict.Ok(20190), decide(ApkFacts("app.ferry", 20190, key)))

    @Test fun otherSignerIsRefused() =
        assertEquals(ApkVerdict.NotFerry("signer"), decide(ApkFacts("app.ferry", 20200, other)))

    @Test fun anExtraSignerIsRefused() =
        assertEquals(ApkVerdict.NotFerry("signer"), decide(ApkFacts("app.ferry", 20200, key + other)))

    @Test fun otherPackageIsRefusedEvenWithFerrysKey() =
        assertEquals(ApkVerdict.NotFerry("package"), decide(ApkFacts("app.ferry.test", 20200, key)))

    @Test fun olderVersionIsRefused() =
        assertEquals(ApkVerdict.NotFerry("older"), decide(ApkFacts("app.ferry", 20185, key)))

    @Test fun unreadableArchiveIsRefused() = assertEquals(ApkVerdict.Unreadable, decide(null))

    @Test fun noSignatureIsRefused() = assertEquals(ApkVerdict.Unreadable, decide(ApkFacts("app.ferry", 20200, emptySet())))

    @Test fun ownSignatureUnreadableRefusesEverything() =
        assertEquals(ApkVerdict.Unreadable, ApkCheck.decide(ApkFacts("app.ferry", 20200, key), "app.ferry", emptySet(), 1))
}
