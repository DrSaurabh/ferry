package app.ferry.core.fs

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 2.2 PC explorer (X1–X5, design §8.1/§8.4, plan §2.3): a place on the PC is a root id + folder/file names below it,
 * never a path. `root` is a drive letter ("C", CI "T") or a quick link ("desktop", "pictures", "inbox", "outbox", …).
 */
@Serializable
data class FsLoc(val root: String, val parts: List<String> = emptyList()) {
    val name: String? get() = parts.lastOrNull()
    fun child(name: String) = FsLoc(root, parts + name)
    fun parent(): FsLoc? = if (parts.isEmpty()) null else FsLoc(root, parts.dropLast(1))
}

/** 2.3: the only way down from a listed entry: its key if it has one, never the name shown. */
fun FsLoc.child(e: FsEntry): FsLoc = child(e.key ?: e.name)

/** One `fs/list` entry; [kind] = folder|photo|video|pdf|text|book|apk|other (design §8.4). */
@Serializable
data class FsEntry(
    val name: String,
    val kind: String = "other",
    val size: Long = 0,
    @SerialName("mtime_ms") val mtimeMs: Long = 0,
    val thumb: Boolean = false,
    @SerialName("online_only") val onlineOnly: Boolean = false,
    /** 2.3 (design §2.2): what goes back in the place instead of [name] when names aren't unique (albums, photos). */
    val key: String? = null,
) {
    val isFolder: Boolean get() = kind == FsKind.FOLDER
    val isMedia: Boolean get() = kind == FsKind.PHOTO || kind == FsKind.VIDEO

    /** 2.3 (design §6): it can only be followed: no tick box, never saved, played or sent (H247). */
    val isShortcut: Boolean get() = kind == FsKind.SHORTCUT

    /** What tells it from the others of its folder: names aren't unique on a phone. */
    val id: String get() = key ?: name

    /** As the screens show it: a shortcut without its ending. */
    val title: String get() = if (isShortcut && name.length > 4 && name.substring(name.length - 4).lowercase() in setOf(".lnk", ".url")) name.dropLast(4) else name
}

object FsKind {
    const val FOLDER = "folder"
    const val PHOTO = "photo"
    const val VIDEO = "video"
    const val PDF = "pdf"
    const val TEXT = "text"
    const val BOOK = "book"
    const val APK = "apk"
    const val SHORTCUT = "shortcut"
    const val OTHER = "other"
}

/** One `fs/roots` row; [kind] = drive|link; [free]/[total] only for drives (null when unknown). */
@Serializable
data class FsRoot(
    val id: String,
    val label: String,
    val kind: String = "link",
    val free: Long? = null,
    val total: Long? = null,
) {
    val isDrive: Boolean get() = kind == "drive"
}

@Serializable
data class FsRoots(
    val roots: List<FsRoot> = emptyList(),
    /** 2.3 (design §2.2): no_access | partial | own_files_only | no_location; unknown ones are ignored. */
    val note: String? = null,
)

/** `fs/list` answer: [path] = display names from the root's label ("C:", "Photos", …), one page of [entries]. */
@Serializable
data class FsListing(
    val path: List<String> = emptyList(),
    val entries: List<FsEntry> = emptyList(),
    val total: Int = 0,
    /** 2.3: as in [FsRoots]. */
    val note: String? = null,
)

/** One `fs/search` result: [parts] = from the root down to the item itself (its name is the last part). */
@Serializable
data class FsHit(
    val parts: List<String> = emptyList(),
    val name: String,
    val kind: String = "other",
    val size: Long = 0,
    @SerialName("mtime_ms") val mtimeMs: Long = 0,
) {
    fun loc(root: String) = FsLoc(root, parts)
    fun entry() = FsEntry(name, kind, size, mtimeMs)
}

@Serializable
data class FsSearch(val results: List<FsHit> = emptyList(), val truncated: Boolean = false)

/** 2.3: where a shortcut on the PC leads (`fs/shortcut`). */
@Serializable
data class ShortcutTarget(val root: String, val parts: List<String> = emptyList(), val kind: String = "other", val name: String = "") {
    val loc: FsLoc get() = FsLoc(root, parts)
}

@Serializable
data class ShortcutAnswer(val target: ShortcutTarget)

/** `POST fs/mkdir` answer (Ph25b; used from Ph27b). */
@Serializable
data class FsMkdirAnswer(val parts: List<String> = emptyList(), val existed: Boolean = false)

/** `POST fs/mkdir` body (Ph27b). */
@Serializable
data class FsMkdirRequest(val root: String, val parts: List<String>, val name: String)

/** One Save-to-phone item (Ph27a, `TransferService.ACTION_SAVE_FS` as JSON): the download row, whose file it is (2.3) and its place there. */
@Serializable
data class FsSaveItem(val file: app.ferry.core.model.OutFile, val device: app.ferry.core.device.DeviceKey, val loc: FsLoc,
    /** The device is a phone or a TV, not a PC: its name stands in the messages, the file's name not in the log. */
    val other: Boolean = false)

/** Sort of `fs/list` (design §4.1, M236(g): two chips, Name ↑ / Date ↓). */
enum class FsSort(val query: String) { Name("name"), Date("date") }

/** Rules of the explorer the UI and the tests share (pure). */
object FsRules {
    /** Design §4.1/M236(g): the grid when at least half of the files and folders are photos/videos. */
    fun gridView(entries: List<FsEntry>): Boolean =
        entries.isNotEmpty() && entries.count { it.isMedia } * 2 >= entries.size

    /** Design §4.2: where Save to phone puts a file — the gallery for photos/videos, Downloads/Ferry otherwise. */
    fun toGallery(kind: String): Boolean = kind == FsKind.PHOTO || kind == FsKind.VIDEO
}
