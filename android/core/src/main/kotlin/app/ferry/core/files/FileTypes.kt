package app.ferry.core.files

/**
 * 2.3 (design §9): what a tap on a file opens, on the phone, on the TV and in Received. Only the ending decides, never the
 * `kind` another device sends. Vectors: `testdata/v2.3/file-types.json`.
 */
object FileTypes {
    enum class Open { Photo, Video, Pdf, Text, Book, Sheet }

    private val types: Map<String, Open> = listOf(
        Open.Photo to "jpg jpeg png gif webp heic heif dng bmp",
        Open.Video to "mp4 m4v webm mkv mov avi 3gp ts wmv flv",
        Open.Pdf to "pdf",
        Open.Text to "txt log csv tsv json xml ini srt yaml md",
        Open.Book to "epub",
    ).flatMap { (open, endings) -> endings.split(' ').map { it to open } }.toMap()

    /** Everything that isn't listed gets the sheet with Save to phone. */
    fun of(name: String): Open {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return Open.Sheet
        val ending = StringBuilder(name.length - dot)
        for (c in name.substring(dot + 1)) ending.append(if (c in 'A'..'Z') c + 32 else c)
        return types[ending.toString()] ?: Open.Sheet
    }
}
