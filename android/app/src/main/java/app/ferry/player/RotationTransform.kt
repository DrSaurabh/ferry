package app.ferry.player

/**
 * Fallback for portrait videos on the TV (design M2 [H77]): the TextureView's matrix that draws a video coded
 * [videoW]×[videoH] with a rotation tag of [rotation] degrees upright and fitted into a [viewW]×[viewH] view (the box
 * swaps for 90/270). Only used when [MANUAL_ROTATION] is true: Media3 rotates a TextureView itself, and B3 is judged
 * from the first real-stick log (`play event=first_frame rotation= unapplied=`); if the picture is still sideways, a
 * 2.1.x build flips the constant. Pure Kotlin (`RotationTransformTest`); [values] is in `Matrix.setValues` order.
 */
object RotationTransform {
    /** M2: one constant, false = Media3 handles the rotation (no second SurfaceView path, PO16d). */
    const val MANUAL_ROTATION = false

    class Result(val values: FloatArray, val boxW: Float, val boxH: Float)

    fun normal(rotation: Int): Int = ((rotation % 360) + 360) % 360

    /** The fitted box of the rotated picture. */
    fun box(viewW: Float, viewH: Float, videoW: Float, videoH: Float, rotation: Int): Pair<Float, Float> {
        val r = normal(rotation)
        val (bw, bh) = if (r == 90 || r == 270) videoH to videoW else videoW to videoH
        if (bw <= 0f || bh <= 0f || viewW <= 0f || viewH <= 0f) return viewW to viewH
        val k = minOf(viewW / bw, viewH / bh)
        return bw * k to bh * k
    }

    /**
     * The TextureView stretches the frame over the whole view; this matrix first scales it to the unrotated fitted
     * size, then rotates it about the view's centre: M = T(c) · R(r) · S(sx, sy) · T(−c).
     */
    fun compute(viewW: Float, viewH: Float, videoW: Float, videoH: Float, rotation: Int): Result {
        val r = normal(rotation)
        val (boxW, boxH) = box(viewW, viewH, videoW, videoH, rotation)
        // Unrotated size of the picture whose rotation is the box.
        val (uw, uh) = if (r == 90 || r == 270) boxH to boxW else boxW to boxH
        val sx = if (viewW > 0f) uw / viewW else 1f
        val sy = if (viewH > 0f) uh / viewH else 1f
        val (cos, sin) = when (r) {
            90 -> 0f to 1f
            180 -> -1f to 0f
            270 -> 0f to -1f
            else -> 1f to 0f
        }
        val cx = viewW / 2f
        val cy = viewH / 2f
        // R·S = [[cos·sx, −sin·sy], [sin·sx, cos·sy]]; translation = c − (R·S)·c.
        val a = cos * sx
        val b = -sin * sy
        val c = sin * sx
        val d = cos * sy
        val tx = cx - (a * cx + b * cy)
        val ty = cy - (c * cx + d * cy)
        return Result(floatArrayOf(a, b, tx, c, d, ty, 0f, 0f, 1f), boxW, boxH)
    }

    /** Where the matrix sends the view point ([x], [y]) (tests). */
    fun map(values: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        (values[0] * x + values[1] * y + values[2]) to (values[3] * x + values[4] * y + values[5])
}
