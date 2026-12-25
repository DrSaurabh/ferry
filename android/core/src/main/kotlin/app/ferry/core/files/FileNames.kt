package app.ferry.core.files

import app.ferry.core.Limits23

/** 2.3: names of files that other devices send. */
object FileNames {
    /**
     * A plain name to save under: no folder, nothing a file system refuses, at most [Limits23.MAX_NAME_BYTES] with its
     * ending kept. As the PC's `sanitize_name`, but the joiners Hindi and emoji need stay, and a leading dot gets a "_"
     * (a `.nomedia` among the photos would hide them all).
     */
    fun clean(raw: String): String {
        val last = raw.substring(maxOf(raw.lastIndexOf('/'), raw.lastIndexOf('\\')) + 1)
        val b = StringBuilder(last.length)
        var i = 0
        while (i < last.length) {
            val cp = last.codePointAt(i)
            i += Character.charCount(cp)
            if (refused(cp)) b.append('_') else b.appendCodePoint(cp)
        }
        var s = b.trim(' ').trimEnd(' ', '.').toString().ifEmpty { "file" }
        if (s[0] == '.') s = "_$s"
        val dot = s.lastIndexOf('.')
        val ext = if (dot > 0 && s.length - dot <= 16) s.substring(dot) else ""
        val stem = s.substring(0, s.length - ext.length)
        val room = Limits23.MAX_NAME_BYTES - bytes(ext)
        if (bytes(stem) <= room) return s
        var end = 0
        var used = 0
        while (true) {
            val cp = stem.codePointAt(end)
            used += bytes(String(Character.toChars(cp)))
            if (used > room) break
            end += Character.charCount(cp)
        }
        return stem.substring(0, end).trimEnd(' ', '.') + ext
    }

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size

    private fun refused(cp: Int): Boolean = cp < 0x20 || (cp < 0x80 && cp.toChar() in "<>:\"|?*") || cp in 0x7f..0x9f ||
        cp in 0xd800..0xdfff || (Character.getType(cp) == Character.FORMAT.toInt() && cp != 0x200c && cp != 0x200d)

    /** What `fs/file` says a file is; players and picture loaders look into the file themselves. */
    fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "pdf" -> "application/pdf"
        "epub" -> "application/epub+zip"
        "txt" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}
