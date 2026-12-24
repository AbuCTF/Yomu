package yomu.engine

import java.io.FileNotFoundException
import java.nio.file.DirectoryNotEmptyException
import kotlin.random.Random

/** Thrown by everything on the pretend disk once the app is dead. */
class Killed : RuntimeException("the app is dead")

enum class Loss {
    /** The app was killed. Everything written so far is there. */
    KILL,

    /** The power went. What was not flushed may be short, full of zeros, or fine, and name changes may be lost in any combination. */
    POWER,

    /** The same, on a disk that says it has flushed and has not. */
    POWER_LYING_DISK,
}

/** A folder tree in memory, with a log of the name changes that are not safe from a power cut yet. */
class World(private val rnd: Random = Random(1), private val honest: Boolean = true, private val lazyLedger: Boolean = false) {
    class F(var data: ByteArray, var safe: ByteArray? = null)
    class D(val kids: LinkedHashMap<String, Any> = LinkedHashMap())
    private class Change(val dirs: Set<D>, val apply: (Map<D, D>) -> Unit)

    var root = D(); private set
    private var safe = D()
    private var twin = HashMap<D, D>().also { it[root] = safe }
    private val log = ArrayList<Change>()
    var steps = 0
    var killAt = -1
    var dead = false
    var room = 1L shl 40
    /** Set to make the next writes fail as on a full disk. */
    var full = false

    private fun step() { if (dead) throw Killed(); if (++steps == killAt) { dead = true; throw Killed() } }
    fun dir(p: String): D? { var d = root; if (p.isEmpty()) return d; for (s in p.split("/")) d = d.kids[s] as? D ?: return null; return d }
    fun file(p: String): F? = dir(up(p))?.kids?.get(name(p)) as? F
    private fun up(p: String) = p.substringBeforeLast("/", "")
    private fun name(p: String) = p.substringAfterLast("/")
    private fun need(p: String) = dir(p) ?: throw FileNotFoundException(p)

    val disk = object : Disk {
        override fun exists(path: String): Boolean { if (dead) throw Killed(); return path.isEmpty() || dir(up(path))?.kids?.containsKey(name(path)) == true }
        override fun list(path: String): List<String> { if (dead) throw Killed(); return dir(path)?.kids?.keys?.toList() ?: emptyList() }
        override fun size(path: String): Long { if (dead) throw Killed(); return file(path)?.data?.size?.toLong() ?: -1 }
        override fun read(path: String): ByteArray? { if (dead) throw Killed(); return file(path)?.data }
        override fun free() = room
        override fun write(path: String, bytes: ByteArray) {
            step(); if (full) throw java.io.IOException("no space left on device")
            val d = need(up(path)); val k = name(path); val f = F(bytes.copyOf(bytes.size / 2))
            d.kids[k] = f; log += Change(setOf(d)) { t -> t[d]?.kids?.set(k, f) }
            step(); f.data = bytes; step()
        }
        override fun writeAt(path: String, at: Long, bytes: ByteArray, count: Int) {
            step(); if (full) throw java.io.IOException("no space left on device")
            val f = file(path) ?: throw FileNotFoundException(path)
            val new = f.data.copyOf(maxOf(f.data.size, at.toInt() + count)); bytes.copyInto(new, at.toInt(), 0, count / 2); f.data = new
            step(); f.data = new.copyOf().also { bytes.copyInto(it, at.toInt(), 0, count) }; step()
        }
        override fun readAt(path: String, at: Long, count: Int): ByteArray? { if (dead) throw Killed(); return file(path)?.data?.takeIf { it.size >= at + count }?.copyOfRange(at.toInt(), at.toInt() + count) }
        override fun sync(path: String) { step(); val f = file(path) ?: throw FileNotFoundException(path); if (honest) f.safe = f.data }
        override fun syncDir(path: String) {
            step(); val d = need(path); if (!honest) return
            val needed = hashSetOf(d); val take = HashSet<Change>()
            for (c in log.asReversed()) if (c.dirs.any { it in needed }) { needed += c.dirs; take += c }
            for (c in log) if (c in take) c.apply(twin)
            log.removeAll(take)
        }
        override fun mkdir(path: String) {
            step(); val d = need(up(path)); val k = name(path); val new = D(); val t2 = D()
            check(k !in d.kids) { "there already: $path" }
            d.kids[k] = new; twin[new] = t2; log += Change(setOf(d)) { t -> t[d]?.kids?.set(k, t2) }
        }
        override fun rename(from: String, to: String) {
            step(); val a = need(up(from)); val b = need(up(to)); val ka = name(from); val kb = name(to)
            val x = a.kids[ka] ?: throw FileNotFoundException(from)
            (b.kids[kb] as? D)?.let { if (it.kids.isNotEmpty()) throw DirectoryNotEmptyException(to) }
            a.kids.remove(ka); b.kids[kb] = x
            log += Change(setOf(a, b)) { t -> val want = if (x is D) t[x]!! else x; if (t[a]?.kids?.get(ka) === want) t[a]!!.kids.remove(ka); t[b]?.kids?.set(kb, want) }
            step()
        }
        override fun delete(path: String) {
            step(); val d = need(up(path)); val k = name(path)
            (d.kids[k] as? D)?.let { if (it.kids.isNotEmpty()) throw DirectoryNotEmptyException(path) }
            d.kids.remove(k); log += Change(setOf(d)) { t -> t[d]?.kids?.remove(k) }
        }
    }

    /** SQLite with synchronous=FULL. If it is lazy, or the disk lies, the newest writes can go with the power. */
    private var past = arrayListOf(emptyMap<String, String>())
    val ledger = object : Ledger {
        override fun all(): Map<String, String> { if (dead) throw Killed(); return past.last() }
        override fun write(changes: Map<String, String?>) {
            step()
            val now = HashMap(past.last()); for ((k, v) in changes) if (v == null) now.remove(k) else now[k] = v
            past.add(now)
            if (honest && !lazyLedger) past = arrayListOf(now) else if (past.size > 12) past.removeAt(0)
            step()
        }
    }
    fun forgetLedger() { past = arrayListOf(emptyMap()) }

    fun crash(loss: Loss) {
        dead = false; killAt = -1; steps = 0
        if (loss == Loss.KILL) return
        for (c in log) if (rnd.nextInt(3) > 0) c.apply(twin)
        log.clear()
        val seen = HashMap<D, D>()
        fun damaged(f: F): F {
            val b = f.safe ?: rnd.nextInt(f.data.size + 1).let { cut -> when (rnd.nextInt(3)) { 0 -> f.data.copyOf(cut); 1 -> f.data.copyOf(cut).copyOf(f.data.size); else -> f.data } }
            return F(b, b)
        }
        fun copy(d: D): D = seen.getOrPut(d) { D().also { n -> for ((k, v) in d.kids) n.kids[k] = if (v is D) copy(v) else damaged(v as F) } }
        root = copy(safe); twin = HashMap()
        fun pair(d: D): D { val t = D(); twin[d] = t; for ((k, v) in d.kids) t.kids[k] = if (v is D) pair(v) else v; return t }
        safe = pair(root)
        if (past.size > 1) repeat(rnd.nextInt(minOf(4, past.size))) { past.removeAt(past.size - 1) }
    }
}

/** The pretend disk, with a hook before every operation. The hook may throw. */
class Hooked(private val d: Disk, var before: (op: String, path: String) -> Unit = { _, _ -> }) : Disk {
    override fun exists(path: String) = d.exists(path)
    override fun list(path: String): List<String> { before("list", path); return d.list(path) }
    override fun size(path: String) = d.size(path)
    override fun read(path: String): ByteArray? { before("read", path); return d.read(path) }
    override fun write(path: String, bytes: ByteArray) { before("write", path); d.write(path, bytes) }
    override fun sync(path: String) { before("sync", path); d.sync(path) }
    override fun syncDir(path: String) { before("syncDir", path); d.syncDir(path) }
    override fun mkdir(path: String) { before("mkdir", path); d.mkdir(path) }
    override fun rename(from: String, to: String) { before("rename", to); d.rename(from, to) }
    override fun delete(path: String) { before("delete", path); d.delete(path) }
    override fun writeAt(path: String, at: Long, bytes: ByteArray, count: Int) { before("writeAt", path); d.writeAt(path, at, bytes, count) }
    override fun readAt(path: String, at: Long, count: Int): ByteArray? { before("readAt", path); return d.readAt(path, at, count) }
    override fun free() = d.free()
}

class HookedLedger(private val l: Ledger, var before: (Map<String, String?>) -> Unit = {}) : Ledger {
    override fun all() = l.all()
    override fun write(changes: Map<String, String?>) { before(changes); l.write(changes) }
}
