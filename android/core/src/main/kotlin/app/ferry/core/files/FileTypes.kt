package app.ferry.core.files

import app.ferry.core.fs.FsKind

/**
 * 2.3 (design §9): what a tap on a file opens, on the phone, on the TV and in Received. Only the ending decides, never the
 * `kind` another device sends. Vectors: `testdata/v2.3/file-types.json`.
 */
object FileTypes {
    enum class Open { Photo, Video, Pdf, Text, Book, Music, Web, Sheet }

    private val types: Map<String, Open> = listOf(
        Open.Photo to "jpg jpeg png gif webp heic heif dng bmp",
        Open.Video to "mp4 m4v webm mkv mov avi 3gp ts wmv flv",
        Open.Pdf to "pdf",
        Open.Text to "txt log csv tsv json xml ini srt yaml md",
        Open.Book to "epub",
        Open.Music to "mp3 m4a aac flac ogg opus wav amr", // Ph59, on the phone
        Open.Web to "html htm", // Ph59, on the phone
    ).flatMap { (open, endings) -> endings.split(' ').map { it to open } }.toMap()

    /** Everything that isn't listed gets the sheet with Save to phone. */
    fun of(name: String): Open {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return Open.Sheet
        val ending = StringBuilder(name.length - dot)
        for (c in name.substring(dot + 1)) ending.append(if (c in 'A'..'Z') c + 32 else c)
        return types[ending.toString()] ?: Open.Sheet
    }

    /** The `kind` this device writes into its own lists (design §8.4 of 2.2): for the icon, never for a decision. */
    fun kind(name: String): String = when (of(name)) {
        Open.Photo -> FsKind.PHOTO
        Open.Video -> FsKind.VIDEO
        Open.Pdf -> FsKind.PDF
        Open.Text -> FsKind.TEXT
        Open.Book -> FsKind.BOOK
        Open.Music, Open.Web -> FsKind.OTHER // as every version of Ferry calls it
        Open.Sheet -> if (name.endsWith(".apk", ignoreCase = true)) FsKind.APK else FsKind.OTHER
    }
}
