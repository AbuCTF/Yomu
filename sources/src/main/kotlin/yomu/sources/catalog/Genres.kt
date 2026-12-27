package yomu.sources.catalog

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Three sites write their genres in three ways: "Sci-fi", "SF" and "Si-fi", or "Demon" and "demons". Here each has one name, and words that say
 * nothing about a story ("Full Color", "Webtoon") are left out.
 */
object Genres {
    /** What a site's words come to. */
    class Read(val genres: Set<String>, val kind: Kind?, val mature: Boolean, val barred: Boolean)

    fun read(words: Iterable<String>): Read {
        val found = LinkedHashSet<String>()
        var kind: Kind? = null
        var mature = false
        var barred = false
        for (word in words) {
            val plain = plain(word)
            if (plain.isEmpty()) continue
            KINDS[plain]?.let { kind = kind ?: it }
            if (plain in BARRED) barred = true
            if (plain in MATURE) mature = true
            found += named(plain)
        }
        return Read(found, kind, mature, barred)
    }

    /** The one name of a genre, or null for a word that is none. */
    fun nameOf(word: String): String? = named(plain(word)).firstOrNull()

    fun kindOf(word: String?): Kind? = word?.let { KINDS[plain(it)] }

    /** The same few hundred words stand on thousands of comics, so each is there once. */
    private val known = ConcurrentHashMap<String, List<String>>()

    private fun named(plain: String): List<String> {
        if (plain.isEmpty() || plain in KINDS || plain in BARRED || plain in SILENT) return emptyList()
        return known.getOrPut(plain) { ALIKE[plain] ?: listOf(plain.replaceFirstChar { it.titlecase(Locale.ROOT) }.let { NAMES[plain] ?: it }) }
    }

    /** Small letters, and one space or none where there may be a line, an underscore or two spaces. */
    private fun plain(word: String): String = word.trim().lowercase(Locale.ROOT).replace(APART, " ").trim(' ', '.', ',', ';', ':')

    private val APART = Regex("""[\s_\-–]+""")

    private val KINDS = mapOf("manhwa" to Kind.MANHWA, "manhua" to Kind.MANHUA, "manga" to Kind.MANGA, "comic" to Kind.COMIC, "comics" to Kind.COMIC)

    /** Comics of these have no place in Yomu. They are in no list, and nobody can look for them here. */
    private val BARRED = setOf("lolicon", "loli", "shotacon", "shota")

    /** Not for children. The first of them are no genres of a story, so nobody finds them among those. */
    private val MATURE_ONLY = setOf("adult", "mature", "smut", "hentai", "erotica", "erotic", "pornographic", "manhwa hot", "18+", "r18", "sexual violence")
    private val MATURE = MATURE_ONLY + setOf("ecchi", "gore", "bloody", "blood")

    /** How it is drawn or sold, and words that nobody would look for. */
    private val SILENT = MATURE_ONLY + setOf(
        "webtoon", "webtoons", "long strip", "full color", "full colour", "color", "official colored", "adaptation", "based on a novel", "novel", "web comic", "one shot", "oneshot",
        "award winning", "4 koma", "4koma", "doujinshi", "anthology", "user created", "fan colored", "unknown", "updating", "n/a", "na", "ac", "ladies", "others", "other",
    )

    private val NAMES = mapOf("mmorpg" to "MMORPG", "isekai" to "Isekai", "girls love" to "Girls’ love", "boys love" to "Boys’ love", "sci fi" to "Sci-fi")

    /** Two or more ways to write the same, and words that are two genres in one. */
    private val ALIKE: Map<String, List<String>> = buildMap {
        fun same(name: String, vararg words: String) = words.forEach { put(it, listOf(name)) }
        same("Sci-fi", "sci fi", "scifi", "sf", "si fi", "science fiction")
        same("Demons", "demon", "demons", "demon lord")
        same("Dungeons", "dungeon", "dungeons", "tower", "towers")
        same("Hunters", "hunter", "hunters")
        same("Monsters", "monster", "monsters")
        same("Monster girls", "monster girl", "monster girls")
        same("Isekai", "isekai", "another world", "gate to another world", "other world", "transmigration", "transported to another world")
        same("Reincarnation", "reincarnation", "rebirth", "reborn")
        same("Regression", "regression", "regressor", "returner")
        same("School life", "school life", "school", "school action")
        same("Shounen", "shounen", "shonen")
        same("Shoujo", "shoujo", "shojo")
        same("Girls’ love", "shoujo ai", "yuri", "girls love", "girls' love", "girls’ love", "gl")
        same("Boys’ love", "shounen ai", "yaoi", "boys love", "boys' love", "boys’ love", "bl")
        same("Overpowered", "overpowered", "overpowered protagonist", "op mc", "munchkin")
        same("Games", "game", "games", "game elements", "video games", "video game", "gaming", "mmorpg", "virtual reality", "vrmmo")
        same("Zombies", "zombie", "zombies")
        same("Modern fantasy", "modern fantasy", "modernfantasy")
        same("Psychological", "psychological", "psychology")
        same("Survival", "survival")
        same("Taming", "tamer", "taming", "beast tamer")
        same("Summoning", "summons", "summoning magic", "summoner")
        same("System", "system", "cheat system", "cheat systems")
        same("Historical", "historical", "history", "ancient style", "joseon dynasty")
        same("Superpowers", "superpower", "super power", "superpowers", "super powers", "special abilities")
        same("Superheroes", "superhero", "super hero", "superheroes")
        same("Sports", "sports", "sport")
        same("Cooking", "cooking", "food", "gourmet")
        same("War", "war", "military", "battle")
        same("Work life", "work life", "office workers", "office life", "employee")
        same("Ghosts", "ghost", "ghosts")
        same("Animals", "animals", "animal", "pets", "pet")
        same("Medical", "medical", "doctor")
        same("Thriller", "thriller", "thrilling")
        same("Gore", "gore", "bloody", "blood")
        same("Post-apocalyptic", "apocalypse", "apocalyptic", "post apocalyptic", "post apocalypse")
        same("Crime", "crime", "mafia", "gangs", "delinquents")
        same("Time travel", "time travel")
        same("Genius", "genius mc", "genius")
        same("Villains", "villain", "villains")
        same("Cultivation", "cultivation", "xianxia", "xuanhuan")
        same("Slice of life", "slice of life")
        same("Martial arts", "martial arts")
        put("fantasy، martial arts", listOf("Fantasy", "Martial arts"))
        put("romantic comedy", listOf("Romance", "Comedy"))
        put("rom com", listOf("Romance", "Comedy"))
        put("battle romance", listOf("Action", "Romance"))
        put("family drama", listOf("Family", "Drama"))
        put("drama seinen", listOf("Drama", "Seinen"))
        put("dark fantasy", listOf("Dark fantasy", "Fantasy"))
        put("high fantasy", listOf("Fantasy"))
    }
}
