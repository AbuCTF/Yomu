package yomu.sources.cbz

/** The picture formats Yomu reads, told apart by their first bytes. File endings are often wrong. */
enum class ImageType(val extension: String) {
    JPEG("jpg"),
    PNG("png"),
    WEBP("webp"),
    GIF("gif"),
    AVIF("avif"),
    ;

    companion object {
        /** How much of a file [of] needs to see. */
        const val HEAD = 64

        fun of(head: ByteArray): ImageType? {
            fun has(at: Int, text: String) =
                head.size >= at + text.length && text.indices.all { head[at + it].toInt() and 0xFF == text[it].code }
            return when {
                has(0, "\u00FF\u00D8\u00FF") -> JPEG
                has(0, "\u0089PNG\r\n\u001A\n") -> PNG
                has(0, "RIFF") && has(8, "WEBP") -> WEBP
                has(0, "GIF87a") || has(0, "GIF89a") -> GIF
                // The brand list ends where this first box does. HEIC pictures start the same way but never name avif.
                has(4, "ftyp") -> AVIF.takeIf {
                    val end = minOf(head.size, head[3].toInt() and 0xFF)
                    (8 until end step 4).any { at -> at + 4 <= end && at != 12 && (has(at, "avif") || has(at, "avis")) }
                }
                else -> null
            }
        }
    }
}

/** Endings that say "I am a page", including formats Yomu cannot show. Such a page is reported, not left out. */
internal val PICTURE_ENDINGS = setOf(
    "jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "avif", "bmp", "heic", "heif", "jxl", "jp2", "tif", "tiff",
)
