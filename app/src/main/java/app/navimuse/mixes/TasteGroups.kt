package app.navimuse.mixes

import app.navimuse.net.Album

/**
 * Your taste as groups of artists, the way Spotify makes its Daily Mixes: each group is artists
 * that sound alike (AudioMuse-AI's artist radio) or play the same kind of music (their genre),
 * and each group becomes one Daily Mix. A wide taste makes more groups (up to six), a narrow one
 * fewer.
 */
object TasteGroups {
    /** Artists looked at, most played first. */
    const val TOP_ARTISTS = 30

    /** Artists in one mix at most; the next one like them starts another mix. */
    const val MAX_ARTISTS = 6

    /** A group needs this share of your plays to be a mix of its own (the biggest always is one). */
    const val MIN_SHARE = 0.04

    /**
     * An artist in your taste: how much you play them ([weight]), their [albums] (most played
     * first) and their [genre] ("Country"). [picked]: only from what you said you like (your
     * favourite artists and genres), not from plays.
     */
    data class Taste(
        val key: String,
        val id: String?,
        val name: String,
        val weight: Double,
        val albums: List<Album>,
        val genre: String?,
        val picked: Boolean,
    )

    /** Artists for one mix, the one you play most first. */
    data class Group(val artists: List<Taste>) {
        val lead: Taste get() = artists.first()
        val weight: Double get() = artists.sumOf { it.weight }

        /** Only from what you picked, with no plays yet. */
        val picked: Boolean get() = artists.all { it.picked }

        /** The genre most of it is ("Country"), if its albums have one. */
        val label: String?
            get() = artists.filter { it.genre != null }
                .groupBy { family(it.genre) }
                .maxByOrNull { (_, t) -> t.sumOf { it.weight } }
                ?.value?.maxByOrNull { it.weight }?.genre
    }

    /** Which artist an album is by (one key per artist). */
    fun artistKey(album: Album): String = album.artistId ?: album.artist.lowercase()

    /**
     * Your artists, most played first, from the albums you play most ([frequent], most played
     * first) and the ones from what you picked ([liked]). An album's weight is its play count when
     * the server gives one, otherwise its place in the list; a picked album counts as much as a
     * typical played one.
     */
    fun tastes(frequent: List<Album>, liked: List<Album> = emptyList()): List<Taste> {
        val played = frequent.distinctBy { it.id }
        val counted = played.any { it.playCount > 0 }
        val weights = played.mapIndexed { i, a ->
            a.id to if (counted) a.playCount.coerceAtLeast(1).toDouble() else (played.size - i).toDouble()
        }.toMap()
        val typical = weights.values.sorted().let { if (it.isEmpty()) 1.0 else it[it.size / 2] }
        val playedIds = weights.keys
        val pickedAlbums = liked.distinctBy { it.id }.filter { it.id !in playedIds }
        val all = played.map { it to weights.getValue(it.id) } + pickedAlbums.map { it to typical }
        return all.groupBy { artistKey(it.first) }.map { (key, albums) ->
            // Albums you play first (most played first), then picked ones.
            val sorted = albums.sortedWith(compareByDescending<Pair<Album, Double>> { it.first.id in playedIds }.thenByDescending { it.second })
            val first = sorted.first().first
            Taste(
                key = key,
                id = first.artistId,
                name = first.artist,
                weight = albums.sumOf { it.second },
                albums = sorted.map { it.first },
                genre = albums.filter { !it.first.genre.isNullOrBlank() }
                    .groupBy { it.first.genre!!.trim() }
                    .maxByOrNull { (_, a) -> a.sumOf { it.second } }?.key,
                picked = albums.none { it.first.id in playedIds },
            )
        }.sortedByDescending { it.weight }
    }

    /**
     * Groups [tastes] (most played first): each artist joins the group it sounds most like
     * ([sounds]: artist → artists that come up in its radio), or failing that one of the same kind
     * of music, or starts its own. A group holds [max] artists at most. With [together] off, each
     * artist is a group of its own (one artist per mix).
     */
    fun group(
        tastes: List<Taste>,
        sounds: Map<String, Set<String>> = emptyMap(),
        together: Boolean = true,
        max: Int = MAX_ARTISTS,
    ): List<Group> {
        if (!together) return tastes.map { Group(listOf(it)) }
        val groups = mutableListOf<MutableList<Taste>>()
        for (t in tastes) {
            val kind = family(t.genre)
            var best = -1
            var bestScore = 0
            groups.forEachIndexed { i, g ->
                // One song that sounds alike doesn't put a country artist in a metal mix.
                if (g.size >= max || clashes(t.genre, listOf(g.first().genre))) return@forEachIndexed
                val alike = g.count { soundsAlike(t, it, sounds) }
                val sameKind = kind != null && g.firstNotNullOfOrNull { family(it.genre) } == kind
                val score = alike * 2 + if (sameKind) 1 else 0
                if (score > bestScore) {
                    best = i
                    bestScore = score
                }
            }
            if (best >= 0) groups[best] += t else groups += mutableListOf(t)
        }
        return groups.map { Group(it) }
    }

    private fun soundsAlike(a: Taste, b: Taste, sounds: Map<String, Set<String>>): Boolean =
        sounds[a.key]?.contains(b.key) == true || sounds[b.key]?.contains(a.key) == true

    /**
     * The groups that become today's mixes, most played first: each needs [minShare] of your plays
     * (so a narrow taste gets fewer mixes), at most [count]. Groups only from what you picked get
     * [likedSlots] of them; with no plays at all, as many as there are.
     */
    fun pick(
        groups: List<Group>,
        count: Int = DailyMixes.COUNT,
        likedSlots: Int = DailyMixes.LIKED_SLOTS,
        minShare: Double = MIN_SHARE,
    ): List<Group> {
        val played = groups.filterNot { it.picked }.sortedByDescending { it.weight }
        val total = played.sumOf { it.weight }
        val big = played.filterIndexed { i, g -> i == 0 || g.weight >= total * minShare }
        val picks = groups.filter { it.picked }
        val allowed = if (big.isEmpty()) count else likedSlots
        val first = big.take(count - minOf(likedSlots, picks.size))
        return (first + picks.take(allowed) + big).distinct().take(count)
    }

    /**
     * The broad kind of music a genre tag is ("Country Rock" and "Bro-Country" are both country),
     * so artists tagged a little differently still go together. Tags it doesn't know stay as they
     * are, so two artists with the same unusual tag still match.
     */
    fun family(genre: String?): String? {
        val g = genre?.lowercase()?.trim().orEmpty()
        if (g.isEmpty()) return null
        return FAMILIES.firstOrNull { (_, words) -> words.any { it in g } }?.first
            ?: g.filter { it.isLetterOrDigit() }.ifEmpty { null }
    }

    /** Kinds of music that go together in a mix, besides each with itself. */
    private val NEAR = listOf(
        setOf("metal", "rock", "punk"),
        setOf("metal", "electronic"),
        setOf("rock", "blues"),
        setOf("rock", "pop"),
        setOf("rock", "folk"),
        setOf("country", "folk", "blues"),
        setOf("country", "pop"),
        setOf("christian", "rock", "metal"),
        setOf("christian", "pop"),
        setOf("christian", "country"),
        setOf("pop", "electronic", "r&b"),
        setOf("pop", "folk"),
        setOf("hip hop", "r&b", "pop"),
        setOf("latin", "pop"),
        setOf("latin", "reggae", "hip hop"),
        setOf("jazz", "blues", "r&b"),
        setOf("jazz", "classical"),
    )

    private val KNOWN by lazy { FAMILIES.map { it.first }.toSet() }

    /**
     * Whether a song tagged [genre] has no place among music tagged [among]: its kind is known, so
     * is theirs, and it goes with none of them (country among metal). Sounding alike isn't enough
     * then. Without tags to go by, nothing clashes.
     */
    fun clashes(genre: String?, among: Collection<String?>): Boolean {
        val kind = family(genre)?.takeIf { it in KNOWN } ?: return false
        val kinds = among.mapNotNull(::family).filter { it in KNOWN }.toSet()
        return kinds.isNotEmpty() && kinds.none { k -> k == kind || NEAR.any { k in it && kind in it } }
    }

    /** First match wins, so "Pop Punk" is punk and "Country Rock" is country. */
    private val FAMILIES = listOf(
        "metal" to listOf("metal", "deathcore", "djent", "grindcore", "industrial", "neue deutsche", "ndh"),
        "punk" to listOf("punk", "emo", "hardcore", "screamo"),
        "country" to listOf("country", "americana", "bluegrass", "honky", "outlaw"),
        "christian" to listOf("christian", "gospel", "worship", "ccm"),
        "hip hop" to listOf("hip hop", "hip-hop", "hiphop", "rap", "trap", "drill", "grime"),
        "r&b" to listOf("r&b", "rnb", "r and b", "rhythm and blues", "soul", "funk"),
        "latin" to listOf("latin", "reggaeton", "salsa", "bachata", "cumbia", "mexican", "corrido", "banda"),
        "reggae" to listOf("reggae", "dancehall", "ska"),
        "electronic" to listOf("electro", "edm", "house", "techno", "trance", "dubstep", "drum and bass", "dnb", "dance", "synth", "ambient", "idm"),
        "jazz" to listOf("jazz", "swing", "bebop"),
        "blues" to listOf("blues"),
        "classical" to listOf("classical", "orchestra", "baroque", "opera", "symphon", "soundtrack", "score"),
        "folk" to listOf("folk", "singer-songwriter", "singer/songwriter", "acoustic"),
        "rock" to listOf("rock", "grunge", "alternative", "indie", "shoegaze", "goth"),
        "pop" to listOf("pop"),
    )

    /** The lists taking turns: a1, b1, c1, a2, b2, … */
    fun <T> takeTurns(lists: List<List<T>>): List<T> {
        val longest = lists.maxOfOrNull { it.size } ?: 0
        return (0 until longest).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }
}
