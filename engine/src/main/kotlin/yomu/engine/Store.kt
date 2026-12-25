package yomu.engine

import java.io.IOException
import java.security.MessageDigest

/**
 * How chapters lie on the disk.
 *
 *     staging/<id>/   pages that have arrived, of a chapter that is not whole or is being repaired
 *     library/<id>/   a whole chapter: page files and manifest.json, which names them
 *     trash/<id>/     a delete that is being carried out
 *
 * Two single steps count: renaming a folder from staging to library, and renaming a new manifest over the old one.
 * The files decide whether a chapter is whole. The rows decide whether it is still wanted.
 */
class Store(private val disk: Disk, private val book: Book, private val boot: Int, private val piece: Int = 1 shl 20, private val off: Off = Off(), private val now: () -> Long = System::currentTimeMillis) {
    /** Safeguards the tests switch off one at a time, to prove that they would notice. */
    data class Off(val flush: Boolean = false, val stagedCheck: Boolean = false, val readBack: Boolean = false, val recovery: Boolean = false)

    /** Chapters open in the reader. Files they may still be showing are kept until they close. */
    val reading = HashSet<String>()

    private fun library(id: String) = "library/$id"
    private fun staging(id: String) = "staging/$id"
    private fun sync(path: String) { if (!off.flush) disk.sync(path) }
    private fun syncDir(path: String) { if (!off.flush) disk.syncDir(path) }
    private var rootSafe = false
    private fun syncRoot() { if (!rootSafe) { syncDir(""); rootSafe = true } }
    /** A chapter has moved into the library. If the start could not flush the three folders themselves, it is made up for here. */
    private fun syncMove() { syncRoot(); syncDir("library"); syncDir("staging") }

    /** Null if there is none, or none that makes sense. An IOException says nothing about the chapter: the next read may well work. */
    fun manifest(id: String): Manifest? =
        try { disk.read("${library(id)}/$MANIFEST")?.let { json.decodeFromString<Manifest>(it.decodeToString()) } } catch (_: IllegalArgumentException) { null }

    /**
     * Runs once at every start, before anything else. It never deletes a good page of a chapter that is still wanted,
     * and it never asks for anything to be downloaded that was not already asked for.
     * It lists three folders and looks inside only where the last stop cut something off, so a big library starts fast.
     */
    fun recover() {
        val fresh = listOf("library", "staging", "trash").filter { !disk.exists(it) }
        for (d in fresh) disk.mkdir(d)
        attempt { syncRoot() } // every time, because the first start may have been cut off here, and then a power cut takes the library
        if (off.recovery) return
        for (id in disk.list("trash")) attempt { wipe("trash/$id") }
        val inLibrary = disk.list("library").toHashSet(); val inStaging = disk.list("staging").toHashSet()
        val found = HashMap<String, Row>()
        for (id in inLibrary) if (id !in book.rows) attempt {
            val m = manifest(id)
            if (m == null) wipe(library(id)) else found[id] = Row(m.label, State.READY).holding(m)
        }
        attempt { book.put(found) }
        val gone = HashMap<String, Row>(); val deleted = ArrayList<String>()
        for ((id, row) in book.rows) attempt {
            when {
                row.state == State.DELETED -> { clear(id); deleted += id }
                id in inLibrary -> if (row.state != State.READY || row.busy || row.untidy || id in inStaging) recoverSaved(id, row)
                row.state == State.READY -> // The rename was lost with the power, or somebody removed the files.
                    gone[id] = row.copy(state = if (id in inStaging && !row.busy) State.WANTED else State.MISSING, fix = emptySet(), renew = false, suspect = emptyMap(), settled = false)
            }
        }
        attempt { book.put(gone) }; if (deleted.isNotEmpty()) attempt { syncDir("library"); book.forget(deleted) } // the move out of the library may not be safe yet
        for (id in inStaging) attempt {
            val row = book.rows[id]
            if (row == null || row.state != State.WANTED && !row.busy) drop(id)
        }
    }

    /** One folder that cannot be read, or a full database, must not keep the app from starting. */
    inline fun attempt(step: () -> Unit) { try { step() } catch (_: IOException) { } }

    private fun recoverSaved(id: String, row: Row) {
        val m = manifest(id)
        if (m == null) { if (row.state != State.MISSING) unreadable(id, row); return }
        val known = row.state == State.READY
        val bad = bad(id, m, deep = !known) // a chapter the rows did not know was whole is read in full
        if (!known) syncMove() // the move itself may not be safe yet
        if (known && row.busy && bringBack(id, row, m)) return
        val now = if (known) row else saved(row)
        book.put(id, now.copy(fix = now.fix.filterTo(HashSet()) { it <= m.pages.size } + bad).holding(m)) // the number behind the last page stands for new ones
        sweep(id, m)
    }

    /**
     * A repair that was cut off has moved some of its pages into the library already.
     * True if it had got as far as the new manifest, and is finished now. If not, the pages go back to where they came from.
     */
    private fun bringBack(id: String, row: Row, m: Manifest): Boolean {
        val files = row.staged.filterValues { it.file != null }
        val moved = files.filterValues { !disk.exists("${staging(id)}/${it.file}") }.ifEmpty { return false }
        val named = m.pages.mapNotNullTo(HashSet()) { it.file }; val there = disk.list(library(id)).filter { it !in named }
        fun spare(p: Page) = there.firstOrNull { it.startsWith(p.file!!.take(4) + "-") && it.endsWith(p.file.substringAfterLast('.')) && good(library(id), p.copy(file = it), deep = true) }
        val new = moved.filter { (i, p) -> m.pages.getOrNull(i)?.let { it.file != null && it.sha256 == p.sha256 && (good(library(id), it, deep = true) || spare(p) == null) } == true } // the old manifest may name the same picture, and its file be the damaged one
        if (new.size == moved.size && files.all { (i, p) -> i in new || p.flaw != null } && (!row.renew || m.pages.size == row.list.size)) { syncDir(library(id)); repaired(id, row, m, boot = -1); return true } // the new manifest itself may not be safe yet, and the power may have gone in the middle, so read it back at once
        for (p in moved.values) {
            val f = spare(p) ?: continue
            makeStaging(id)
            disk.rename("${library(id)}/$f", "${staging(id)}/${p.file}")
        }
        return false
    }

    private fun saved(row: Row) = row.copy(state = State.READY, list = emptyList(), staged = emptyMap(), trouble = emptyMap(), fix = emptySet(), renew = false, suspect = emptyMap(), packed = null, why = null, asideUntil = 0, asideFor = 0, savedOnBoot = boot, settled = false)

    /** Chapters saved before the last phone restart that have not been read back since. */
    fun unsettled(): List<String> = if (off.readBack) emptyList() else book.rows.filter { (_, r) -> r.state == State.READY && !r.settled && r.savedOnBoot != boot }.keys.toList()

    /** Reads every byte of a chapter and marks what is bad. The Verify button, and once by itself after a phone restart. */
    fun verify(id: String, gapsToo: Boolean) {
        val row = book.rows[id]?.takeIf { it.state == State.READY } ?: return
        val m = manifest(id) ?: return unreadable(id, row)
        val bad = bad(id, m, deep = true)
        if (gapsToo) m.pages.forEachIndexed { i, p -> if (p.file == null || (p.flaw == Flaw.DAMAGED || p.file.endsWith(".bin")) && !p.sure) bad += i }
        book.put(id, row.copy(fix = row.fix + bad, trouble = if (gapsToo) emptyMap() else row.trouble, settled = row.savedOnBoot >= 0 && row.savedOnBoot != boot || row.settled, savedOnBoot = if (row.savedOnBoot < 0) boot else row.savedOnBoot).holding(m)) // read before a restart, it may have come from memory
        if (!row.busy) sweep(id, m)
    }

    /** Only compares sizes, so it is quick enough to run whenever a chapter is opened. */
    fun glance(id: String) {
        val row = book.rows[id]?.takeIf { it.state == State.READY } ?: return
        val m = try { manifest(id) } catch (_: IOException) { return } ?: return unreadable(id, row)
        val bad = bad(id, m, deep = false)
        if (bad.isNotEmpty()) book.put(id, row.copy(fix = row.fix + bad))
    }

    /** One read that fails is enough to mark a page. Takes the mark from those that are whole after all, or a page that is fine would make way for whatever its source has now. */
    fun unmark(id: String) {
        val row = book.rows.getValue(id); val pages = manifest(id)?.pages.orEmpty()
        fun isWhole(i: Int) = pages.getOrNull(i)?.let { it.file != null && it.flaw == null && i !in row.suspect && !isDoubted(it) && good(library(id), it, deep = true) } == true
        val whole = look("marked/$id", most = 0) { row.fix.filter { it < row.pages && isWhole(it) } }
        if (whole.isNotEmpty()) book.put(id, row.copy(fix = row.fix - whole.toSet()))
    }

    /** A folder without a manifest that can be read. Only a disk that ignores flushes, or a dying one, gets here. The chapter is wanted, so fetch it again. */
    private fun unreadable(id: String, row: Row) {
        if (!disk.exists(library(id))) { book.put(id, row.copy(state = State.MISSING, fix = emptySet(), renew = false, suspect = emptyMap(), staged = emptyMap())); return }
        book.put(id, row.copy(state = State.WANTED, staged = emptyMap(), packed = null, fix = emptySet(), renew = false, suspect = emptyMap(), settled = false))
        drop(id)
        disk.rename(library(id), staging(id)); syncDir("library"); syncDir("staging") // out of the way
    }

    private fun bad(id: String, m: Manifest, deep: Boolean): HashSet<Int> { // sizes alone say nothing about what can be read. And in a chapter that came as one file, one bad page costs all of it
        fun find() = m.pages.indices.filterTo(HashSet()) { !good(library(id), m.pages[it], deep) }
        return if (deep) look(library(id), most = if (m.pages.any { it.sure }) 0 else 3) { find() } else find()
    }

    /** Reads that failed since [look] began. One is a bad spot. Many at once are trouble with the disk or with the app, which says nothing about the pages unless it is the same at the next look. */
    private var failedReads = 0
    private val doubtful = HashMap<String, Long>()
    private fun <T> look(what: String, most: Int = 3, block: () -> T): T {
        failedReads = 0; val found = block()
        if (failedReads > most && now() - doubtful.getOrPut(what) { now() } < 30_000) throw IOException("$failedReads pages cannot be read")
        doubtful -= what; return found
    }

    private fun good(dir: String, p: Page, deep: Boolean): Boolean {
        val file = p.file ?: return true
        if (disk.size("$dir/$file") != p.bytes.toLong()) return false
        return !deep || try { disk.read("$dir/$file")?.let { sha256(it) == p.sha256 } == true } catch (_: IOException) { failedReads++; false } // a worn-out spot on the disk
    }

    /** For a save that failed: if the chapter is in the library already, it is whole. */
    fun moved(id: String) { if (disk.exists(library(id))) checkStaged(id) }

    /** Pages kept from before this start count only if their checksum still matches: a power cut can leave zeros behind. */
    fun checkStaged(id: String) {
        var row = book.rows[id] ?: return
        if (disk.exists(library(id))) {
            if (row.state == State.WANTED) { recoverSaved(id, row); if (book.rows[id]?.state != State.WANTED) return } // it was moved, and then something failed
            else if (row.busy) manifest(id)?.let { if (bringBack(id, row, it)) return }
            row = book.rows.getValue(id)
        }
        val packed = row.packed
        val kept = look(staging(id)) { if (packed == null || packed.here) row.staged.filterValues { good(staging(id), it, deep = !off.stagedCheck) }
            else row.staged.filter { (i, p) -> hash(zip(id), i.toLong() * piece, p.bytes) == p.sha256 } }
        if (kept.size != row.staged.size) book.put(id, row.copy(staged = kept))
    }

    /** New names whose folder has been flushed since. If that failed, or the app was killed before it, it is made up for with the next page. */
    private val named = HashSet<String>()
    private fun safeName(path: String, dir: String) { if (path !in named) { syncDir(dir); named += path } }
    private fun makeStaging(id: String) { if (!disk.exists(staging(id))) { named -= staging(id); named -= zip(id); disk.mkdir(staging(id)) }; safeName(staging(id), "staging") }

    /** Puts one good page aside for its chapter. [again] means that it can be had again for nothing, so it need not be recorded at once. */
    fun stage(id: String, index: Int, format: String, bytes: ByteArray, page: Page, again: Boolean = false) {
        makeStaging(id)
        val name = "${(index + 1).toString().padStart(4, '0')}.$format" // String.format would use the digits of the phone's language
        disk.write("${staging(id)}/$name.part", bytes); sync("${staging(id)}/$name.part") // now, so that saving the chapter is quick
        disk.rename("${staging(id)}/$name.part", "${staging(id)}/$name"); if (!again) syncDir(staging(id)) // or a power cut takes the name of the file
        note(id, index, page.copy(file = name), again)
    }

    /** Whether this picture turned up in so many places that it is perhaps only a "not available", and nobody has seen yet that it belongs there. */
    private fun isDoubted(p: Page) = book.note("repeat/${p.sha256}").let { it != null && it != "real" }

    /** Takes a page of the longer version from the saved one. False if it has to be fetched: only a page without a fault that has the same name in the same place is surely the same. */
    fun takeOver(id: String, index: Int): Boolean {
        val row = book.rows.getValue(id); val want = row.list[index]
        val page = manifest(id)?.pages?.getOrNull(index)?.takeIf { it.flaw == null && index !in row.fix && it.name != null && it.name == want.name } ?: return false
        if (isDoubted(page)) return false // what finds out about it counts on every page being fetched again
        if (want.bytes != null && want.bytes != page.bytes.toLong() || want.sha256 != null && want.sha256 != page.sha256) return false
        val file = page.file ?: return false
        val bytes = look("over/$id/$index", most = 0) { try { disk.read("${library(id)}/$file") } catch (_: IOException) { failedReads++; null } } // a read that failed once does not cost a page
        if (bytes == null || sha256(bytes) != page.sha256) return false
        stage(id, index, file.substringAfterLast('.'), bytes, page, again = true); return true
    }

    /** Where the file of a [Packed] chapter is put together. */
    fun zip(id: String) = "${staging(id)}/$ZIP"

    /** False if the file has gone since it was here, or is not as long as it was. */
    fun hasZip(id: String) = disk.size(zip(id)) == book.rows[id]?.packed?.size

    /** Makes an empty file, or keeps the one that is there. */
    fun startZip(id: String) {
        makeStaging(id)
        if (!disk.exists(zip(id))) { named -= zip(id); disk.write(zip(id), ByteArray(0)) }; safeName(zip(id), staging(id))
    }

    fun stagePiece(id: String, index: Int, bytes: ByteArray) {
        startZip(id); disk.writeAt(zip(id), index.toLong() * piece, bytes); sync(zip(id))
        note(id, index, Page(ZIP, bytes.size, sha256(bytes)))
    }

    /** All of the file is here. Flushed once now, so that its pages can be taken out one by one, also after a restart. */
    fun unpackFrom(id: String, names: List<String>) {
        sync(zip(id)); syncDir(staging(id)); syncDir("staging")
        val row = book.rows.getValue(id)
        book.put(id, row.copy(packed = row.packed!!.copy(here = true, sum = sum(row)), list = names.map { Want(it) }, staged = emptyMap(), trouble = emptyMap()))
    }

    /** Takes the pages that came out of a file off the disk again. The file stays, so nothing has to be fetched for them. */
    fun clearPages(id: String, needs: Long) {
        for (f in disk.list(staging(id))) if (f != ZIP) disk.delete("${staging(id)}/$f")
        val row = book.rows.getValue(id); book.put(id, row.copy(packed = row.packed!!.copy(needs = needs), staged = emptyMap()))
    }

    fun sum(row: Row) = sha256(row.staged.entries.sortedBy { it.key }.joinToString { it.value.sha256 }.toByteArray())

    private fun hash(path: String, at: Long, count: Int): String? {
        val d = MessageDigest.getInstance("SHA-256"); var n = 0
        while (n < count) { val b = try { disk.readAt(path, at + n, minOf(1 shl 20, count - n)) } catch (_: IOException) { failedReads += if (count > piece) 4 else 1; null } ?: return null; d.update(b); n += b.size }
        return hex(d.digest())
    }

    /** Records a page that is there, or one that the source has lost. */
    fun note(id: String, index: Int, page: Page, again: Boolean = false) {
        val row = book.rows.getValue(id).let { it.copy(staged = it.staged + (index to page), trouble = it.trouble - index) }
        if (again) book.hold(id, row) else book.put(id, row)
    }

    /** Every page is in: make it durable and move it to the library. */
    fun save(id: String) {
        book.release(); val row = book.rows.getValue(id)
        val m = Manifest(label = row.label, pages = row.list.indices.map { row.staged.getValue(it) })
        val dir = staging(id)
        if (!disk.exists(dir)) disk.mkdir(dir)
        val keep = m.pages.mapNotNullTo(HashSet()) { it.file }
        for (p in m.pages) if (!good(dir, p, deep = false)) throw IOException("${p.file} has gone since it was put aside")
        syncDir(dir) // the pages are flushed already. Before the file they were unpacked from goes
        disk.write("$dir/$MANIFEST", json.encodeToString(m).toByteArray()); sync("$dir/$MANIFEST")
        for (f in disk.list(dir)) if (f !in keep && f != MANIFEST) disk.delete("$dir/$f") // half-written files from an earlier stop. The file they were unpacked from goes last, because the pages can be had from it again
        syncDir(dir)
        disk.rename(dir, library(id)) // the step that counts
        syncMove()
        book.put(id, saved(row).holding(m))
    }

    /** The marked pages of a saved chapter are in: bring them over under new names, then swap the manifest. False if a longer version is not better than the saved one, and then nothing has changed. */
    fun saveRepair(id: String): Boolean {
        book.release(); val row = book.rows.getValue(id); val old = manifest(id) ?: run { unreadable(id, row); return true }
        val lib = library(id)
        // A changed page list: every page is new, and the old version stays readable until this point. An old page is better than none.
        fun was(i: Int) = if (!row.renew) old.pages.getOrNull(i) else row.list.getOrNull(i)?.name?.let { n -> old.pages.getOrNull(i)?.takeIf { it.name == n } ?: old.pages.singleOrNull { it.name == n } } // a page put in front moves the others
        val flawed = (row.list.indices + row.staged.keys).filter { i -> row.staged[i].let { it?.file == null || it.flaw != null } && (row.renew || i in row.staged) }
        val marked = if (row.grows) row.fix.mapNotNull(old.pages::getOrNull) else emptyList()
        val sound = look("old/$id", most = 0) { (flawed.mapNotNull(::was) + marked).filterTo(HashSet()) { good(lib, it, deep = true) } } // before anything is moved, and a read that failed once does not cost a page
        fun kept(i: Int) = was(i)?.takeIf { row.staged[i].let { n -> n?.file == null || n.flaw != null && it.flaw == null && book.note("repeat/${it.sha256}") != STAND_IN } && it in sound }
        if (row.grows && !isBetter(row, old.pages, sound, row.list.indices.map { i -> kept(i) ?: row.staged[i]?.takeIf { it.file != null } })) return false
        val pages = (if (row.renew) row.list.mapIndexed { i, w -> kept(i) ?: Page(null, name = w.name, flaw = Flaw.GONE) } else old.pages).toMutableList()
        for ((i, p) in row.staged) {
            if (i !in pages.indices || row.renew && pages[i].file != null) continue
            // Nothing better came, and what is here is as good as when it was saved.
            if (!row.renew && (p.file == null || p.flaw == Flaw.DAMAGED || p.flaw != null && pages[i].flaw == null) && book.note("repeat/${pages[i].sha256}") != STAND_IN && pages[i].file != null && pages[i] in sound) continue
            if (p.file == null) { // The source has lost it. A damaged file is better than none.
                if (row.renew) continue
                if (pages[i].file != null) pages[i] = (try { disk.read("$lib/${pages[i].file}") } catch (_: IOException) { null })?.let { pages[i].copy(bytes = it.size, sha256 = sha256(it), flaw = Flaw.DAMAGED, sure = false) } ?: Page(null, name = pages[i].name, flaw = Flaw.GONE)
                continue
            }
            val (stem, ext) = p.file.substringBefore('.').take(4) to p.file.substringAfterLast('.')
            val name = generateSequence(1) { it + 1 }.map { "$stem-$it.$ext" }.first { !disk.exists("$lib/$it") }
            disk.rename("${staging(id)}/${p.file}", "$lib/$name")
            pages[i] = p.copy(file = name)
        }
        val m = old.copy(pages = pages)
        disk.write("$lib/$MANIFEST.new", json.encodeToString(m).toByteArray()); sync("$lib/$MANIFEST.new"); syncDir(lib)
        disk.rename("$lib/$MANIFEST.new", "$lib/$MANIFEST") // the step that counts
        syncDir(lib)
        repaired(id, row, m)
        return true
    }

    /**
     * Whether the longer version has more pages than are [saved], and all of those. Each has to be in it with the same picture, or with the same name in the same place.
     * Of any other, nobody knows what has become of it. Only one that is broken or doubtful may give way to a whole one that is new. One in [Row.fix] is no loss if its file is really damaged, and not [sound].
     */
    private fun isBetter(row: Row, saved: List<Page>, sound: Set<Page>, longer: List<Page?>): Boolean {
        if (longer.count { it != null } <= saved.count { it.file != null }) return false
        val there = longer.mapNotNullTo(HashSet()) { it?.sha256 }; val here = saved.mapTo(HashSet()) { it.sha256 }
        fun isNamed(i: Int, p: Page) = p.name != null && p.name == row.list.getOrNull(i)?.name
        fun isMended(i: Int, p: Page) = (p.flaw != null || isDoubted(p)) && longer.getOrNull(i)?.let { it.flaw == null && it.sha256 !in here } == true
        return saved.withIndex().all { (i, p) -> p.file == null || i in row.fix && p !in sound || p.sha256 in there || isNamed(i, p) || isMended(i, p) }
    }

    private fun repaired(id: String, row: Row, m: Manifest, boot: Int = this.boot) {
        val now = book.rows.getValue(id) // a page marked in the meantime keeps its mark
        book.put(id, now.copy(untidy = true, fix = if (row.renew) emptySet() else now.fix - row.staged.keys, renew = false, packed = null, suspect = now.suspect - row.staged.keys,
            list = emptyList(), staged = emptyMap(), trouble = if (row.renew) emptyMap() else now.trouble - row.staged.keys, why = null, asideUntil = 0, asideFor = 0, savedOnBoot = boot, settled = false).holding(m))
        drop(id)
        sweep(id, m)
    }

    /** Nothing left to fetch for a saved chapter: forget the page list and leftovers in staging. */
    fun settleRepair(id: String) {
        val row = book.rows[id]?.takeIf { it.state == State.READY && !it.busy } ?: return
        drop(id); book.put(id, row.copy(list = emptyList(), staged = emptyMap(), packed = null))
    }

    /** Cancel and delete are the same thing. It is recorded first, so the next start finishes it if it is cut off. */
    fun delete(id: String) { markDeleted(listOf(id)); if (book.rows[id] != null) { clear(id); book.forget(listOf(id)) } }

    fun markDeleted(ids: Collection<String>) = book.put(ids.mapNotNull { id -> book.rows[id]?.let { id to Row(it.label, State.DELETED) } }.toMap())

    /** False if the chapter has been asked for again in the meantime. */
    fun isDeleted(id: String) = book.rows[id]?.state == State.DELETED

    /** Also clears the way for a chapter that is asked for again after its folder was damaged from outside. */
    fun clear(id: String) {
        if (disk.exists(library(id))) {
            if (disk.exists("trash/$id")) wipe("trash/$id")
            disk.rename(library(id), "trash/$id"); syncDir("library"); syncDir("trash") // before the row goes, or the folder could come back as an unknown chapter
            wipe("trash/$id")
        }
        drop(id)
    }

    /** Deletes files the manifest does not name: left over from a repair, or replaced by one. */
    fun sweep(id: String, m: Manifest? = manifest(id)) {
        if (book.rows[id]?.needsWork == false) drop(id)
        if (m == null || id in reading) return
        val isUntidy = book.rows[id]?.untidy == true
        if (isUntidy) syncDir(library(id)) // if that failed after the last change, a power cut could bring back the manifest that names these files
        val keep = m.pages.mapNotNullTo(HashSet()) { it.file }
        for (f in disk.list(library(id))) if (f !in keep && f != MANIFEST) disk.delete("${library(id)}/$f")
        if (isUntidy) book.put(id, book.rows.getValue(id).copy(untidy = false).holding(m)) // it may be the new manifest although nobody heard of it
    }

    fun left(id: String) = disk.exists(library(id)) || disk.exists(staging(id)) || disk.exists("trash/$id")
    fun drop(id: String) { if (disk.exists(staging(id))) wipe(staging(id)) }

    private fun wipe(dir: String) { for (f in disk.list(dir)) disk.delete("$dir/$f"); disk.delete(dir) }

    private fun Row.holding(m: Manifest) = copy(label = if (label.seriesTitle.isEmpty()) m.label else label, pages = m.pages.size, bytes = m.pages.sumOf { it.bytes.toLong() }, gaps = m.pages.count { it.flaw == Flaw.GONE }, flawed = m.pages.count { it.flaw != null && it.flaw != Flaw.GONE })

    companion object { const val MANIFEST = "manifest.json"; const val ZIP = "chapter.zip"; const val STAND_IN = "stand-in" }
}
