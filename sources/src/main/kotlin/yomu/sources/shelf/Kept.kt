package yomu.sources.shelf

import java.io.File
import java.io.IOException

/** The newest lists, on the phone. Null as the [folder] keeps nothing. */
internal class Kept(private val folder: File?) {
    fun read(path: String): ByteArray? = folder?.let { File(it, path) }?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    /** All of it or nothing. If there is no room, it is fetched again the next time. */
    fun write(path: String, bytes: ByteArray) {
        val file = File(folder ?: return, path)
        val part = File(file.path + ".part")
        try {
            file.parentFile?.mkdirs()
            part.writeBytes(bytes)
            if (!part.renameTo(file)) part.delete()
        } catch (_: IOException) {
            part.delete()
        }
    }
}
