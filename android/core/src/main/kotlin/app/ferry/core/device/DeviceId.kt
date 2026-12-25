package app.ferry.core.device

import app.ferry.core.util.Hex
import java.security.SecureRandom

/** 2.3 (design §1.1): the hidden id of a device, 16 of 0-9 a-f; vectors `testdata/v2.3/ids.json`. */
object DeviceId {
    const val LENGTH = 16

    fun new(random: SecureRandom = SecureRandom()): String = Hex.encode(ByteArray(LENGTH / 2).also { random.nextBytes(it) })

    fun ok(s: String?): Boolean = s != null && s.length == LENGTH && s.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Rule 0, H241: a request whose `X-Ferry-To` is [to] is for another device than [own]. Missing or empty = no check;
     * a receiver that has no id yet refuses every named one.
     */
    fun wrongDevice(own: String?, to: String?): Boolean = !to.isNullOrEmpty() && to != own
}
