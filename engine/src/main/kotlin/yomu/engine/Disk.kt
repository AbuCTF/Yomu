package yomu.engine

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption

/**
 * The few file operations the engine uses. The crash tests swap in a pretend disk that can lose power at any step.
 * Paths are relative and use forward slashes. Failures are IOExceptions.
 */
interface Disk {
    fun exists(path: String): Boolean

    /** Names in a folder, without anything below them. Empty if there is no such folder. */
    fun list(path: String): List<String>

    /** Size in bytes, or -1 if there is no such file. */
    fun size(path: String): Long
    fun read(path: String): ByteArray?

    /** Creates or replaces a file. Nothing is safe from a power cut until [sync]. */
    fun write(path: String, bytes: ByteArray)
    fun sync(path: String)

    /** For a file that may be larger than memory. It has to exist already. */
    fun writeAt(path: String, at: Long, bytes: ByteArray, count: Int = bytes.size)

    /** Null if the file is missing or too short. */
    fun readAt(path: String, at: Long, count: Int): ByteArray?

    /** Makes new, renamed and deleted names in a folder safe from a power cut. */
    fun syncDir(path: String)
    fun mkdir(path: String)

    /** One step: it has happened or it has not. Replaces a file, and fails on a folder that is not empty. */
    fun rename(from: String, to: String)
    fun delete(path: String)
    fun free(): Long
}

/** [flush] is there so that Android can use Os.fsync, which reports errors that FileChannel hides. */
class FileDisk(private val root: Path, private val flush: (Path) -> Unit = ::force) : Disk {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    fun path(path: String): Path = if (path.isEmpty()) root else root.resolve(path)

    override fun exists(path: String) = Files.exists(path(path))
    override fun list(path: String): List<String> {
        val dir = path(path)
        if (!Files.isDirectory(dir)) return emptyList()
        return try { Files.newDirectoryStream(dir).use { s -> s.map { it.fileName.toString() } } } catch (e: DirectoryIteratorException) { throw e.cause!! }
    }
    override fun size(path: String) = path(path).let { if (Files.isRegularFile(it)) Files.size(it) else -1 }
    override fun read(path: String): ByteArray? = try { Files.readAllBytes(path(path)) } catch (_: NoSuchFileException) { null }
    override fun write(path: String, bytes: ByteArray) { Files.write(path(path), bytes) }
    override fun writeAt(path: String, at: Long, bytes: ByteArray, count: Int) = FileChannel.open(path(path), StandardOpenOption.WRITE).use { c ->
        val b = ByteBuffer.wrap(bytes, 0, count)
        while (b.hasRemaining()) c.write(b, at + b.position())
    }
    override fun readAt(path: String, at: Long, count: Int): ByteArray? = try {
        FileChannel.open(path(path), StandardOpenOption.READ).use { c ->
            val b = ByteBuffer.allocate(count)
            while (b.hasRemaining()) if (c.read(b, at + b.position()) < 0) return null
            b.array()
        }
    } catch (_: NoSuchFileException) { null }
    /** Android's own calls throw an ErrnoException, which is no IOException. */
    override fun sync(path: String) { try { flush(path(path)) } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException(e) } }
    override fun syncDir(path: String) { if (!windows) sync(path) } // Windows has no such call; the tests also run there
    override fun mkdir(path: String) { Files.createDirectories(root); Files.createDirectory(path(path)) }
    override fun rename(from: String, to: String) {
        val target = path(to)
        if (Files.isDirectory(target)) {
            if (list(to).isNotEmpty()) throw DirectoryNotEmptyException(to)
            if (windows) Files.delete(target) // there a folder cannot take the place of an empty one in one step
        }
        Files.move(path(from), target, ATOMIC_MOVE)
    }
    override fun delete(path: String) { Files.deleteIfExists(path(path)) }
    override fun free() = root.toFile().usableSpace

    private companion object {
        @Throws(IOException::class)
        fun force(path: Path) = FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
    }
}
