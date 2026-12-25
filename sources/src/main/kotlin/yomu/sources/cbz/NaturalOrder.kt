package yomu.sources.cbz

/**
 * Orders file names the way people number pages: "page 2" before "page 10", "Ch 9/1.jpg" before "Ch 10/1.jpg".
 * Folders are compared one level at a time, and capitals and leading zeros do not count unless nothing else differs.
 */
val naturalOrder: Comparator<String> = Comparator { a, b ->
    val byPath = comparePaths(a.split('/'), b.split('/'))
    if (byPath != 0) byPath else a.compareTo(b)
}

private fun comparePaths(a: List<String>, b: List<String>): Int {
    for (level in 0 until minOf(a.size, b.size)) {
        val (nameA, endA) = split(a[level], isFile = level == a.lastIndex)
        val (nameB, endB) = split(b[level], isFile = level == b.lastIndex)
        // Without its ending first: "1.jpg" goes before "1-2.jpg", although "-" sorts before ".".
        val byName = compareNames(nameA, nameB)
        if (byName != 0) return byName
        val byEnding = compareNames(endA, endB)
        if (byEnding != 0) return byEnding
        // "Ch 1" and "Ch 01" are two folders, and their pages must not be shuffled together.
        if (level < a.lastIndex && level < b.lastIndex && a[level] != b[level]) return a[level].compareTo(b[level])
    }
    return a.size.compareTo(b.size)
}

/** Only an ending with a letter in it is one, so the ".5" in "Chapter 10.5" stays part of the name. */
private fun split(name: String, isFile: Boolean): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    if (!isFile || dot <= 0 || name.substring(dot).none { it.isLetter() }) return name to ""
    return name.substring(0, dot) to name.substring(dot + 1)
}

private fun compareNames(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val endA = a.endOfDigits(i)
            val endB = b.endOfDigits(j)
            val byNumber = compareNumbers(a.digits(i, endA), b.digits(j, endB))
            if (byNumber != 0) return byNumber
            i = endA
            j = endB
        } else {
            val byLetter = a[i].rank().compareTo(b[j].rank())
            if (byLetter != 0) return byLetter
            i++
            j++
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

/** Every digit, full-width ones too, sorts where "0" does. Otherwise the order would contradict itself. */
private fun Char.rank(): Char = if (isDigit()) '0' else uppercaseChar().lowercaseChar()

private fun String.endOfDigits(from: Int): Int {
    var end = from
    while (end < length && this[end].isDigit()) end++
    return end
}

/** As text, because a file name can hold more digits than any number type. */
private fun String.digits(from: Int, to: Int): String =
    substring(from, to).map { '0' + (it.digitToIntOrNull() ?: 0) }.joinToString("").trimStart('0')

private fun compareNumbers(a: String, b: String): Int =
    if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
