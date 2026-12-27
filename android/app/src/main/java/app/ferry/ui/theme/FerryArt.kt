package app.ferry.ui.theme

import androidx.compose.ui.graphics.Color

/** 2.3 Ph58: the colours of the guide's small pictures (photo tiles: sky above, sky below, ground, sun). Decoration only. */
object FerryArt {
    class Tile(val top: Color, val bottom: Color, val ground: Color, val sun: Color)

    val tiles: List<Tile> = listOf(
        Tile(Color(0xFF5BA3D0), Color(0xFF3A5F96), Color(0xFF241E4E), Color(0xFFA9C6FF)),
        Tile(Color(0xFFD79A62), Color(0xFF9A6238), Color(0xFF39401C), Color(0xFFFFE3A1)),
        Tile(Color(0xFF63D18A), Color(0xFF379158), Color(0xFF1D4348), Color(0xFFA6FFC7)),
        Tile(Color(0xFF8F67D8), Color(0xFF583A96), Color(0xFF4A1E3E), Color(0xFFDDB4FF)),
        Tile(Color(0xFF62BFD0), Color(0xFF3C8A9C), Color(0xFF2B1E52), Color(0xFFA6DFFF)),
        Tile(Color(0xFFD8BD62), Color(0xFF97803A), Color(0xFF3A451D), Color(0xFFFFF1A1)),
        Tile(Color(0xFFDB6E9E), Color(0xFF97406A), Color(0xFF4B2A1E), Color(0xFFFFC0DA)),
        Tile(Color(0xFF7189DB), Color(0xFF43589F), Color(0xFF2A1E52), Color(0xFFC0CDFF)),
        Tile(Color(0xFFDB7C67), Color(0xFF9A4B3B), Color(0xFF33451D), Color(0xFFFFD0B0)),
    )
    val paper = Color(0xFFE9EDF3)
    val ink = Color(0xFF6B778A)
}
