package app.ferry.core.cast

import app.ferry.core.FerryJson
import app.ferry.core.model.CopyInfo
import app.ferry.core.model.TvStateV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ph32 (M2, B388; §0.3 mixed versions, plan rows [PO209]): copy to the TV and "Update Ferry on the TV" against a 2.1
 * TV (api 2, no `accepts`), a 2.2 TV before Ph32 (api 3, no `accepts`) and a Ph32 TV; version order of the offer.
 */
class TvFeaturesTest {
    private val tv21 = FerryJson.decodeFromString(
        TvStateV2.serializer(),
        """{"api":2,"app":"2.1.185","device":"Fire TV","screen":"home","kind":"idle","source":"none","caps":{}}""",
    )
    private val tv22old = TvStateV2(api = 3, app = "2.2.339", device = "Fire TV")
    private val tv22 = TvStateV2(api = 3, app = "2.2.350", device = "Fire TV", accepts = TvFeatures.OWN)

    @Test
    fun api2TvGetsTheUpdateFirstAnswer() {
        assertNull(tv21.accepts)
        assertEquals(TvFeatures.Answer.OldTv, TvFeatures.copyAnswer(tv21))
        assertEquals(TvFeatures.Answer.OldTv, TvFeatures.installAnswer(tv21))
        assertTrue("a 2.1 TV is offered the update", TvFeatures.offerUpdate(tv21, "2.2.350"))
    }

    @Test
    fun api3TvBeforePh32GetsTheSameAnswer() {
        assertEquals(TvFeatures.Answer.OldTv, TvFeatures.copyAnswer(tv22old))
        assertEquals(TvFeatures.Answer.OldTv, TvFeatures.installAnswer(tv22old))
    }

    @Test
    fun ph32TvTakesCopyAndInstall() {
        assertEquals(TvFeatures.Answer.Go, TvFeatures.copyAnswer(tv22))
        assertEquals(TvFeatures.Answer.Go, TvFeatures.installAnswer(tv22))
        assertEquals(TvFeatures.Answer.NoTv, TvFeatures.copyAnswer(null))
        val back = FerryJson.decodeFromString(TvStateV2.serializer(), FerryJson.encodeToString(TvStateV2.serializer(),
            tv22.copy(copy = CopyInfo(3, CopyInfo.COPY, "a.pdf", CopyInfo.RUNNING, 10, 100, from = "vivo"))))
        assertEquals(listOf("copy", "install"), back.accepts)
        assertEquals(CopyInfo.RUNNING, back.copy?.state)
        assertFalse(back.copy!!.done)
    }

    @Test
    fun updateOfferedOnlyToAnOlderTv() {
        assertTrue(TvFeatures.tvOlder("2.2.339", "2.2.350"))
        assertFalse(TvFeatures.tvOlder("2.2.350", "2.2.350"))
        assertFalse(TvFeatures.tvOlder("2.2.351", "2.2.350"))
        assertTrue(TvFeatures.tvOlder("2.1.185", "2.2.0-dev.12"))
        assertTrue(TvFeatures.tvOlder("2.2.0-dev.10", "2.2.0-dev.12"))
        assertFalse(TvFeatures.tvOlder(null, "2.2.350"))
        assertFalse(TvFeatures.tvOlder("weird", "2.2.350"))
        assertFalse(TvFeatures.offerUpdate(null, "2.2.350"))
        assertFalse(TvFeatures.offerUpdate(tv22, "2.2.350"))
    }
}
