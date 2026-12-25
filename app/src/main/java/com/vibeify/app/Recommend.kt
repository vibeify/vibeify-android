package com.vibeify.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * VIBEIFY hybrid recommendation engine (Android, fully on-device).
 *
 * Mirrors the website engine (vibeify-music/src/services/recommend.ts) at
 * app scale: candidates are only the Home sections already loaded, so
 * this adds no API, network or Firebase calls and nothing is uploaded.
 *
 * Three signals are blended per candidate, plus a popularity prior:
 *  1. Content-based - taste profile (liked / recent / playlists /
 *     followed artists / search history) matched against the candidate's
 *     artists, curated similar-artist clusters, language and mood.
 *  2. Collaborative - item-item / artist-artist co-occurrence learned
 *     from this user's own playlists, liked set and recent windows,
 *     cosine-normalised. Honest limit: there is no cross-user data in
 *     this app, so this is implicit-feedback CF on-device (artists this
 *     user saves/plays together are treated as similar for this user),
 *     not server-side collaborative filtering. No data is faked.
 *  3. Listening behaviour - recency and repeat-heard penalties,
 *     already-liked / already-in-playlist deprioritisation, daypart
 *     mood boost, junk-variant (cover/karaoke/slowed/remix...) penalty
 *     and a short-clip filter.
 *
 * Weights (points, sum 100) slide with signal strength so cold start
 * reweights instead of breaking: no history = popularity/content lanes
 * (content 15, CF 0, behaviour 10, popularity 75); full history =
 * content 45, CF 25, behaviour 15, popularity 15. Selection then
 * enforces diversity: max 2 tracks per lead artist, no back-to-back
 * same artist, dedupe by normalised title, roughly 70/30
 * taste/explore in Recommended (80/20 in Made For You).
 *
 * Pure Kotlin with no Android dependencies: [home] takes the hour of
 * day as a parameter so the whole engine is unit-testable as-is.
 */
object Recommend {

    /** One scored candidate with its full score breakdown and reason. */
    enum class SignalType { LIKE, PLAYLIST, NOT_INTERESTED, REPLAY, COMPLETE, EARLY_SKIP, PLAY, SKIP, SEARCH, SHARE } data class Signal(val track: Track, val type: SignalType, val atMillis: Long) data class Scored(
        val track: Track,
        val score: Double,
        val content: Double,
        val collaborative: Double,
        val behaviour: Double,
        val popularity: Double,
        val reason: String,
        /** true = discovery pick, false = from the user's own taste. */
        val explore: Boolean,
    )

    data class HomeRows(
        val madeForYou: List<Scored>,
        val recommended: List<Scored>,
        /** false for a guest / empty library: Made For You stays hidden. */
        val personalized: Boolean, val dailyMix: List<Scored> = emptyList(), val heavyRotation: List<Track> = emptyList(), val becauseYouListened: List<Scored> = emptyList(), val becauseArtist: String = "", val discover: List<Scored> = emptyList(), val discoverWeekly: List<Scored> = emptyList(), val hiddenGems: List<Scored> = emptyList(),
    )

    // ---------------------------------------------------------- clusters ---
    // Compact port of the website CLUSTERS: artists in one cluster are
    // similar to each other, nearer entries are closer neighbours.
    private val CLUSTERS: List<List<String>> = listOf(
        // Hindi romantic male playback
        listOf("Arijit Singh", "Atif Aslam", "Armaan Malik", "Jubin Nautiyal",
            "Darshan Raval", "Vishal Mishra", "B Praak", "Stebin Ben",
            "Ankit Tiwari", "Akhil Sachdeva", "Papon", "Javed Ali",
            "Mohit Chauhan", "KK", "Shaan", "Sachet Tandon"),
        // Hindi female playback
        listOf("Shreya Ghoshal", "Sunidhi Chauhan", "Palak Muchhal",
            "Tulsi Kumar", "Asees Kaur", "Jonita Gandhi", "Shilpa Rao",
            "Neha Kakkar", "Alka Yagnik", "Monali Thakur",
            "Parampara Tandon", "Dhvani Bhanushali", "Kanika Kapoor"),
        // Punjabi pop
        listOf("Diljit Dosanjh", "AP Dhillon", "Karan Aujla", "Shubh",
            "Guru Randhawa", "Harrdy Sandhu", "Jass Manak", "Parmish Verma",
            "Ammy Virk", "Mankirt Aulakh", "Sidhu Moose Wala", "Bohemia"),
        // Desi hip-hop / rap-pop
        listOf("Yo Yo Honey Singh", "Badshah", "Divine", "Raftaar", "Ikka",
            "King", "Emiway Bantai", "MC Stan", "Seedhe Maut", "Kr\$na"),
        // Indie / acoustic Hindi
        listOf("Prateek Kuhad", "Anuv Jain", "Aditya Rikhari", "Zaeden",
            "Ritviz", "The Local Train", "Ankur Tewari", "Osho Jain",
            "When Chai Met Toast", "Faheem Abdullah"),
        // Composers / music directors
        listOf("A.R. Rahman", "Pritam", "Amit Trivedi", "Vishal-Shekhar",
            "Shankar-Ehsaan-Loy", "Mithoon", "Tanishk Bagchi",
            "Sachet-Parampara", "Himesh Reshammiya", "Anirudh Ravichander",
            "Jaani", "Shankar Mahadevan", "Sukhwinder Singh", "Arko"),
        // Sufi / ghazal / soulful
        listOf("Nusrat Fateh Ali Khan", "Rahat Fateh Ali Khan",
            "Kailash Kher", "Jagjit Singh", "Pankaj Udhas", "Ghulam Ali",
            "Hariharan", "Suresh Wadkar"),
        // Golden era / 90s classics
        listOf("Kishore Kumar", "Mohammed Rafi", "Lata Mangeshkar",
            "Asha Bhosle", "Mukesh", "Kumar Sanu", "Udit Narayan",
            "Sonu Nigam", "Abhijeet Bhattacharya", "Manna Dey"),
        // English pop
        listOf("Ed Sheeran", "Justin Bieber", "Shawn Mendes",
            "Charlie Puth", "Bruno Mars", "Dua Lipa", "Ariana Grande",
            "Taylor Swift", "Billie Eilish", "The Weeknd", "Post Malone",
            "Selena Gomez"),
        // English bands / EDM
        listOf("Imagine Dragons", "Coldplay", "OneRepublic", "Maroon 5",
            "Alan Walker", "Marshmello", "The Chainsmokers", "Avicii",
            "Linkin Park"),
        // Bhojpuri
        listOf("Pawan Singh", "Khesari Lal Yadav", "Ritesh Pandey",
            "Pramod Premi Yadav", "Neelkamal Singh", "Shilpi Raj",
            "Antara Singh Priyanka", "Arvind Akela Kallu"),
        // Devotional
        listOf("Anup Jalota", "Anuradha Paudwal", "Narendra Chanchal",
            "Gulshan Kumar", "Lakhbir Singh Lakkha"),
    )

    private enum class Lang { HINDI, PUNJABI, ENGLISH, BHOJPURI, OTHER }
    private enum class Mood { ROMANTIC, SAD, PARTY, CHILL, ENERGETIC, DEVOTIONAL, NOSTALGIC }

    // artistKey -> (cluster index, position in cluster), first cluster wins.
    private val CLUSTER_OF: Map<String, Pair<Int, Int>> = buildMap {
        CLUSTERS.forEachIndexed { ci, cluster ->
            cluster.forEachIndexed { pos, name ->
                val key = artistKey(name)
                if (key !in this) put(key, ci to pos)
            }
        }
    }
    private val KNOWN_ARTISTS: List<Pair<String, String>> =
        CLUSTERS.flatten().map { it to artistKey(it) }

    private val HINDI_WORDS = Regex(
        "\\b(dil|ishq|pyaar|pyar|mohabbat|tere|tera|meri|mera|tum|tumhi|hai|ho|na|" +
            "naina|sajna|sanam|jaan|zindagi|raat|chand|baarish|aashiqui|deewana|" +
            "bewafa|dard|judai|tanhai|khuda|rab|soniye|heer|ranjha|gal|kudi|" +
            "mundya|nach|bhangra)\\b", RegexOption.IGNORE_CASE)
    private val ENGLISH_WORDS = Regex(
        "\\b(love|you|me|my|the|night|heart|dance|baby|forever|stay|perfect|" +
            "beautiful|someone|without|never|always|fire|light|dream|young|free)\\b",
        RegexOption.IGNORE_CASE)
    private val MOOD_WORDS: Map<Mood, Regex> = mapOf(
        Mood.ROMANTIC to Regex("\\b(ishq|pyaar|pyar|mohabbat|dil|sanam|sajna|naina|aashiqui|deewana|romantic|love|heer|soniye|jaan)\\b", RegexOption.IGNORE_CASE),
        Mood.SAD to Regex("\\b(dard|judai|tanhai|bewafa|rona|aansoo|gam|gham|adhura|toota|bichhad|sad|alone|broken)\\b", RegexOption.IGNORE_CASE),
        Mood.PARTY to Regex("\\b(party|dance|nach|dj|bhangra|club|groove|swag|bottle|daaru|peg)\\b", RegexOption.IGNORE_CASE),
        Mood.CHILL to Regex("\\b(lofi|lo-fi|chill|slow|acoustic|unplugged|sukoon|raat|baarish|coffee|midnight)\\b", RegexOption.IGNORE_CASE),
        Mood.ENERGETIC to Regex("\\b(workout|gym|power|boss|king|attitude|motivation|zinda|josh|fire|beast)\\b", RegexOption.IGNORE_CASE),
        Mood.DEVOTIONAL to Regex("\\b(bhajan|aarti|shiv|krishna|ram|hanuman|mata|devi|bhakti|chalisa|mantra)\\b", RegexOption.IGNORE_CASE),
        Mood.NOSTALGIC to Regex("\\b(90s|80s|old|classic|retro|evergreen|golden|purane)\\b", RegexOption.IGNORE_CASE),
    )
    private val JUNK_TITLE = Regex(
        "\\b(cover|karaoke|instrumental|ringtone|status|whatsapp|slowed|sped up|" +
            "bass boosted|8d audio|nightcore|reverb|lofi version|remix|mashup|" +
            "tribute version)\\b", RegexOption.IGNORE_CASE)
    private val FRESH_TITLE = Regex("\\b(202[56]|new song|latest)\\b", RegexOption.IGNORE_CASE)
    private val NON_KEY = Regex("[^a-z0-9]+")
    private val CREDIT_SPLIT = Regex(",|&|\\bfeat\\.?\\b|\\bft\\.?\\b", RegexOption.IGNORE_CASE)
    private val BRACKETED = Regex("\\(.*?\\)|\\[.*?\\]")
    private val FEAT_TAIL = Regex("\\b(feat\\.?|ft|featuring)\\b.*$", RegexOption.IGNORE_CASE)
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val YEAR = Regex("\\b(19|20)\\d{2}\\b")

    // ------------------------------------------------------------ basics ---

    fun artistKey(name: String): String =
        NON_KEY.replace(name.lowercase(), " ").trim()

    /** Credited artists, lead first (max 4, like the website). */
    private fun creditsOf(t: Track): List<String> =
        CREDIT_SPLIT.split(t.artist).map { it.trim() }
            .filter { it.isNotEmpty() }.take(4)

    private fun leadKey(t: Track): String =
        creditsOf(t).firstOrNull()?.let { artistKey(it) } ?: ""

    /** Normalised title for dedupe; keeps Unicode letters so Hindi
     *  titles do not collapse to empty and slip past every dedupe. */
    fun normTitle(title: String): String {
        var s = title.lowercase()
        s = BRACKETED.replace(s, " ")
        s = FEAT_TAIL.replace(s, " ")
        s = NON_WORD.replace(s, " ")
        s = YEAR.replace(s, " ")
        return s.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun detectLanguage(t: Track): Lang {
        when (CLUSTER_OF[leadKey(t)]?.first) {
            2 -> return Lang.PUNJABI
            8, 9 -> return Lang.ENGLISH
            10 -> return Lang.BHOJPURI
        }
        val text = t.title + " " + t.artist
        if (text.contains("punjabi", ignoreCase = true)) return Lang.PUNJABI
        if (text.contains("bhojpuri", ignoreCase = true)) return Lang.BHOJPURI
        val hindi = HINDI_WORDS.containsMatchIn(text)
        val english = ENGLISH_WORDS.containsMatchIn(text)
        return if (english && !hindi) Lang.ENGLISH else Lang.HINDI
    }

    private fun detectMoods(t: Track): List<Mood> {
        val text = t.title + " " + t.artist
        val moods = Mood.entries.filter { MOOD_WORDS[it]?.containsMatchIn(text) == true }
        return if (CLUSTER_OF[leadKey(t)]?.first == 7 && Mood.NOSTALGIC !in moods)
            moods + Mood.NOSTALGIC else moods
    }

    // ------------------------------------------------------ taste profile ---

    private class Profile(
        val artistWeights: Map<String, Double>,
        val artistNames: Map<String, String>,
        val topArtists: List<Pair<String, Double>>, // key -> weight, desc
        val languages: Map<Lang, Double>,
        val moods: Map<Mood, Double>,
        val likedIds: Set<String>,
        val likedTitles: Set<String>,
        val playlistTitles: Set<String>,
        val recentPosById: Map<String, Int>,
        val recentPosByTitle: Map<String, Int>,
        /** 0 = cold start, 1 = full history; drives weight reweighting. */
        val strength: Double,
    ) {
        val hasHistory: Boolean get() = strength > 0.0
        val maxWeight: Double get() = topArtists.firstOrNull()?.second ?: 1.0
        val topMood: Mood? get() = moods.maxByOrNull { it.value }?.key
    }

    private fun buildProfile(
        liked: List<Track>, recent: List<Track>, playlists: List<Playlist>,
        followedArtists: List<String>, searchHistory: List<String>,
    ): Profile {
        val weights = HashMap<String, Double>()
        val names = HashMap<String, String>()
        val languages = HashMap<Lang, Double>()
        val moods = HashMap<Mood, Double>()

        fun addArtist(name: String, w: Double) {
            if (w <= 0.0) return
            val key = artistKey(name)
            if (key.length < 2) return
            weights[key] = (weights[key] ?: 0.0) + w
            if (key !in names) names[key] = name.trim()
        }
        fun addTrack(t: Track, w: Double) {
            creditsOf(t).forEachIndexed { i, c -> addArtist(c, if (i == 0) w else w * 0.45) }
            val lang = detectLanguage(t)
            languages[lang] = (languages[lang] ?: 0.0) + w
            for (m in detectMoods(t)) moods[m] = (moods[m] ?: 0.0) + w * 0.6
        }

        // Liked is the strongest explicit signal; recent decays by
        // position (most recent first, as stored by the app).
        liked.take(300).forEachIndexed { i, t -> addTrack(t, 3.0 * 0.995.pow(i)) }
        recent.take(50).forEachIndexed { i, t -> addTrack(t, 2.6 * 0.93.pow(i)) }
        followedArtists.forEach { name ->
            addArtist(name, 4.0)
            when (CLUSTER_OF[artistKey(name)]?.first) {
                2 -> languages[Lang.PUNJABI] = (languages[Lang.PUNJABI] ?: 0.0) + 2.0
                8, 9 -> languages[Lang.ENGLISH] = (languages[Lang.ENGLISH] ?: 0.0) + 2.0
                10 -> languages[Lang.BHOJPURI] = (languages[Lang.BHOJPURI] ?: 0.0) + 2.0
            }
        }
        // Playlists are real taste, capped per lead artist so one big
        // playlist cannot drown out likes and recent listening.
        val playlistPerArtist = HashMap<String, Int>()
        var playlistTracks = 0
        for (p in playlists) {
            for (t in p.tracks) {
                playlistTracks++
                val lead = leadKey(t)
                if ((playlistPerArtist[lead] ?: 0) >= 4) continue
                playlistPerArtist[lead] = (playlistPerArtist[lead] ?: 0) + 1
                addTrack(t, 1.1)
            }
        }
        // Search intent counts before a play: a searched artist, mood or
        // language is a deliberate signal (decayed by search recency).
        val searches = searchHistory.map { it.trim() }
            .filter { it.length >= 3 }.distinct().take(8)
        searches.forEachIndexed { i, q ->
            val decay = 0.85.pow(i)
            val qk = artistKey(q)
            val hit = KNOWN_ARTISTS.firstOrNull { (_, key) ->
                qk == key || (qk.length >= 4 && key.length >= 4 &&
                    (qk.contains(key) || key.contains(qk)))
            }
            if (hit != null) addArtist(hit.first, 2.4 * decay)
            for ((mood, re) in MOOD_WORDS)
                if (re.containsMatchIn(q)) moods[mood] = (moods[mood] ?: 0.0) + 1.6 * decay
            val lang = when {
                q.contains("punjabi", true) -> Lang.PUNJABI
                q.contains("bhojpuri", true) -> Lang.BHOJPURI
                q.contains("english", true) -> Lang.ENGLISH
                q.contains("hindi", true) || q.contains("bollywood", true) -> Lang.HINDI
                else -> null
            }
            if (lang != null) languages[lang] = (languages[lang] ?: 0.0) + 2.0 * decay
        }

        val signals = liked.size + recent.size + followedArtists.size * 2 +
            playlistTracks / 4 + searches.size
        val strength = min(1.0, signals / 15.0)
        if (strength == 0.0) {
            // Cold-start lanes: broad popularity priors so a guest still
            // gets a sensible language/mood mix, not a random shuffle.
            languages[Lang.HINDI] = 5.0; languages[Lang.PUNJABI] = 2.0
            languages[Lang.ENGLISH] = 2.0; languages[Lang.BHOJPURI] = 1.0
            moods[Mood.ROMANTIC] = 1.0
        }
        return Profile(
            artistWeights = weights,
            artistNames = names,
            topArtists = weights.entries.map { it.key to it.value }
                .sortedByDescending { it.second }.take(12),
            languages = languages,
            moods = moods,
            likedIds = liked.map { it.id }.toSet(),
            likedTitles = liked.map { normTitle(it.title) }.toSet(),
            playlistTitles = playlists.flatMap { p -> p.tracks.map { normTitle(it.title) } }.toSet(),
            recentPosById = recent.mapIndexed { i, t -> t.id to i }.toMap(),
            recentPosByTitle = recent.mapIndexed { i, t -> normTitle(t.title) to i }.toMap(),
            strength = strength,
        )
    }

    // ------------------------------------------------- collaborative (CF) ---
    // On-device implicit-feedback CF: baskets of artists the user saved
    // or heard together (each playlist, sliding windows over liked and
    // recent, co-credits on one track). Pair counts are basket-size
    // normalised so one huge playlist cannot dominate, and similarity
    // is cosine over basket frequencies. Bounds: at most 30 playlists
    // x 60 tracks, 120 liked / 50 recent in windows, 32 artists per
    // basket - a few tens of thousands of pair updates worst case.

    private class CoOccurrence(
        private val pairs: Map<String, Double>,
        private val freq: Map<String, Double>,
    ) {
        fun similarity(a: String, b: String): Double {
            if (a == b || a.isEmpty() || b.isEmpty()) return 0.0
            val co = pairs[if (a < b) "$a|$b" else "$b|$a"] ?: return 0.0
            val denom = sqrt((freq[a] ?: 0.0) * (freq[b] ?: 0.0))
            return if (denom <= 0.0) 0.0 else min(1.0, co / denom)
        }
    }

    private fun buildCoOccurrence(
        liked: List<Track>, recent: List<Track>, playlists: List<Playlist>,
    ): CoOccurrence {
        val pairs = HashMap<String, Double>()
        val freq = HashMap<String, Double>()
        fun addBasket(artistKeys: Collection<String>, weight: Double) {
            val basket = artistKeys.filter { it.length >= 2 }.distinct().take(32)
            if (basket.size < 2) return
            for (a in basket) freq[a] = (freq[a] ?: 0.0) + weight
            val inc = weight * 2.0 / basket.size
            for (i in basket.indices) for (j in i + 1 until basket.size) {
                val a = basket[i]; val b = basket[j]
                val key = if (a < b) "$a|$b" else "$b|$a"
                pairs[key] = (pairs[key] ?: 0.0) + inc
            }
        }
        fun windows(tracks: List<Track>, size: Int, step: Int, weight: Double) {
            var start = 0
            while (start < tracks.size) {
                addBasket(tracks.subList(start, min(tracks.size, start + size))
                    .map { leadKey(it) }, weight)
                if (start + size >= tracks.size) break
                start += step
            }
        }
        playlists.take(30).forEach { p ->
            addBasket(p.tracks.take(60).map { leadKey(it) }, 1.0)
        }
        windows(liked.take(120), size = 8, step = 4, weight = 1.2)
        windows(recent.take(50), size = 6, step = 3, weight = 0.8)
        // Artists credited together on one liked/recent track.
        (liked.take(60) + recent.take(30)).forEach { t ->
            addBasket(creditsOf(t).map { artistKey(it) }, 0.7)
        }
        return CoOccurrence(pairs, freq)
    }

    // ------------------------------------------------------------ scoring ---

    private class Candidate(
        var track: Track,
        var bestPos: Int,
        var pools: Int,
        var trending: Boolean,
        var freshSection: Boolean,
    )

    private fun candidatesOf(sections: Map<String, List<Track>>): List<Candidate> {
        val byId = LinkedHashMap<String, Candidate>()
        for ((title, tracks) in sections) {
            val seenInSection = HashSet<String>()
            tracks.forEachIndexed { pos, t ->
                if (t.id.isBlank() || t.title.isBlank()) return@forEachIndexed
                val existing = byId[t.id]
                if (existing == null) {
                    byId[t.id] = Candidate(t, pos, 1,
                        title.contains("Trending", true) || title.contains("Popular", true),
                        title.contains("New", true))
                } else {
                    if (seenInSection.add(t.id)) existing.pools++
                    existing.bestPos = min(existing.bestPos, pos)
                    existing.trending = existing.trending ||
                        title.contains("Trending", true) || title.contains("Popular", true)
                    existing.freshSection = existing.freshSection ||
                        title.contains("New", true)
                    // Keep the fuller-length / artwork-bearing copy.
                    if ((t.duration >= 100 && existing.track.duration < 100) ||
                        (existing.track.art.isBlank() && t.art.isNotBlank()))
                        existing.track = t
                }
                seenInSection.add(t.id)
            }
        }
        return byId.values.toList()
    }

    private fun daypartMoods(hourOfDay: Int): Set<Mood> = when {
        hourOfDay < 6 -> setOf(Mood.CHILL, Mood.SAD)
        hourOfDay < 11 -> setOf(Mood.ENERGETIC, Mood.DEVOTIONAL)
        hourOfDay < 17 -> setOf(Mood.ENERGETIC, Mood.PARTY)
        hourOfDay < 22 -> setOf(Mood.PARTY, Mood.ROMANTIC)
        else -> setOf(Mood.CHILL, Mood.ROMANTIC)
    }

    private fun scoreAll(
        candidates: List<Candidate>, profile: Profile,
        co: CoOccurrence, hourOfDay: Int,
    ): List<Scored> {
        val s = profile.strength
        // Cold start reweights to popularity lanes; full history is
        // content 45 / CF 25 / behaviour 15 / popularity 15.
        val wContent = 15.0 + 30.0 * s
        val wCf = 25.0 * s
        val wBehaviour = 10.0 + 5.0 * s
        val wPopularity = 75.0 - 60.0 * s

        val totalLang = profile.languages.values.sum().takeIf { it > 0.0 } ?: 1.0
        val totalMood = profile.moods.values.sum().takeIf { it > 0.0 } ?: 1.0
        val topForCf = profile.topArtists.take(8)
        val cfWeightSum = topForCf.sumOf { it.second / profile.maxWeight }
            .takeIf { it > 0.0 } ?: 1.0
        val daypart = daypartMoods(hourOfDay)

        // Short clips (<100s) are dropped when enough full-length
        // candidates remain to fill the rows, else kept with a penalty.
        val fullLength = candidates.filter { it.track.duration == 0 || it.track.duration >= 100 }
        val pool = if (fullLength.size >= 24) fullLength else candidates

        val out = ArrayList<Scored>(pool.size)
        for (c in pool) {
            val t = c.track
            val titleKey = normTitle(t.title)
            if (titleKey.isEmpty()) continue
            // Already liked: never recommend it back.
            if (t.id in profile.likedIds || titleKey in profile.likedTitles) continue

            val credits = creditsOf(t)
            val lead = leadKey(t)

            // --- content: artist affinity + cluster similarity + lang/mood
            var affinity = 0.0
            var affinityName = ""
            credits.forEachIndexed { i, name ->
                val w = (profile.artistWeights[artistKey(name)] ?: 0.0) / profile.maxWeight
                val v = if (i == 0) w else w * 0.5
                if (v > affinity) { affinity = v; affinityName = name }
            }
            var similar = 0.0
            var similarTo = ""
            val leadCluster = CLUSTER_OF[lead]
            if (leadCluster != null && profile.hasHistory) {
                for ((topKey, topWeight) in profile.topArtists.take(4)) {
                    if (topKey == lead) continue
                    val topCluster = CLUSTER_OF[topKey] ?: continue
                    if (topCluster.first != leadCluster.first) continue
                    val distance = kotlin.math.abs(topCluster.second - leadCluster.second)
                    val v = (topWeight / profile.maxWeight) / (1.0 + distance * 0.35)
                    if (v > similar) {
                        similar = v
                        similarTo = profile.artistNames[topKey] ?: topKey
                    }
                }
            }
            val langShare = (profile.languages[detectLanguage(t)] ?: 0.0) / totalLang
            val trackMoods = detectMoods(t)
            val moodShare = trackMoods.maxOfOrNull { (profile.moods[it] ?: 0.0) / totalMood } ?: 0.0
            val contentRaw = min(1.0,
                affinity * 0.62 + similar * 0.18 + langShare * 0.12 + moodShare * 0.08)

            // --- collaborative: cosine co-occurrence with top artists,
            // affinity-weighted; self-similarity excluded so CF stays a
            // discovery signal distinct from direct artist affinity.
            var cfRaw = 0.0
            if (wCf > 0.0) {
                var acc = 0.0
                for ((topKey, topWeight) in topForCf) {
                    var sim = co.similarity(lead, topKey)
                    credits.drop(1).forEach { name ->
                        sim = max(sim, co.similarity(artistKey(name), topKey) * 0.5)
                    }
                    acc += sim * (topWeight / profile.maxWeight)
                }
                cfRaw = min(1.0, acc / cfWeightSum)
            }

            // --- behaviour: daypart/fresh boosts, repeat and junk penalties
            var behaviourRaw = 0.0
            if (trackMoods.any { it in daypart }) behaviourRaw += 0.35
            if (FRESH_TITLE.containsMatchIn(t.title)) behaviourRaw += 0.15
            if (JUNK_TITLE.containsMatchIn(t.title)) behaviourRaw -= 0.9
            if (t.duration in 1 until 100) behaviourRaw -= 0.8
            if (t.art.isBlank()) behaviourRaw -= 0.15
            // Repeat-heard: the app stores recent deduped by id, so
            // recency position is the repeat proxy (heard just now =
            // strongest penalty, fading down the list).
            val recentPos = profile.recentPosById[t.id]
                ?: profile.recentPosByTitle[titleKey]
            if (recentPos != null) behaviourRaw -= 0.9 * 0.85.pow(recentPos)
            // Already saved in a playlist: known, not a discovery.
            if (titleKey in profile.playlistTitles) behaviourRaw -= 0.55
            behaviourRaw = behaviourRaw.coerceIn(-1.2, 0.6)

            // --- popularity prior: early section position + surfaced by
            // several sections + trending/new section membership.
            val popularityRaw = min(1.0,
                max(0.0, 1.0 - c.bestPos / 18.0) * 0.62 +
                    min(1.0, (c.pools - 1) / 3.0) * 0.28 +
                    (if (c.trending) 0.15 else 0.0) +
                    (if (c.freshSection) 0.10 else 0.0))

            val topMood = profile.topMood
            val content = wContent * contentRaw
            val collaborative = wCf * cfRaw
            val behaviour = wBehaviour * behaviourRaw
            val popularity = wPopularity * popularityRaw
            val reason = when {
                affinity >= 0.25 -> "Because you like $affinityName"
                cfRaw >= 0.35 -> "Fans of your favourites play this"
                similar >= 0.25 && similarTo.isNotEmpty() -> "Similar to $similarTo"
                profile.hasHistory && topMood != null && topMood in trackMoods ->
                    "For your ${topMood.name.lowercase()} mood"
                c.trending -> "Trending now"
                c.freshSection -> "New release pick"
                profile.hasHistory -> "New for you"
                else -> "Popular right now"
            }
            out.add(Scored(
                track = t,
                score = content + collaborative + behaviour + popularity,
                content = content,
                collaborative = collaborative,
                behaviour = behaviour,
                popularity = popularity,
                reason = reason,
                explore = affinity < 0.18,
            ))
        }
        return out
    }

    // ---------------------------------------------------------- selection ---

    /** Greedy diversity pick: artist cap, taste/explore mix, title
     *  dedupe, then no back-to-back same lead artist. */
    private fun selectDiverse(
        scored: List<Scored>, count: Int, exploreRatio: Double,
        usedTitles: MutableSet<String>,
    ): List<Scored> {
        val sorted = scored.sortedByDescending { it.score }
        val exploreTarget = (count * exploreRatio).roundToInt()
        val picked = ArrayList<Scored>(count)
        val perArtist = HashMap<String, Int>()
        var explorePicked = 0

        fun tryPick(r: Scored, respectMix: Boolean, respectCap: Boolean): Boolean {
            val titleKey = normTitle(r.track.title)
            if (titleKey in usedTitles) return false
            if (picked.any { it.track.id == r.track.id }) return false
            val lead = leadKey(r.track)
            if (respectCap && (perArtist[lead] ?: 0) >= 2) return false
            if (respectMix) {
                if (r.explore && explorePicked >= exploreTarget) return false
                if (!r.explore && picked.size - explorePicked >= count - exploreTarget)
                    return false
            }
            picked.add(r)
            usedTitles.add(titleKey)
            perArtist[lead] = (perArtist[lead] ?: 0) + 1
            if (r.explore) explorePicked++
            return true
        }
        for (r in sorted) { if (picked.size >= count) break; tryPick(r, true, true) }
        // Fill gaps ignoring the mix, then (last resort) the artist cap,
        // so a row never comes back thin when candidates exist.
        for (r in sorted) { if (picked.size >= count) break; tryPick(r, false, true) }
        for (r in sorted) { if (picked.size >= count) break; tryPick(r, false, false) }

        // Interleave so the same lead artist never plays back-to-back
        // when another pick can go next.
        val ordered = ArrayList<Scored>(picked.size)
        val rest = picked.toMutableList()
        while (rest.isNotEmpty()) {
            val prevLead = ordered.lastOrNull()?.let { leadKey(it.track) }
            var idx = rest.indexOfFirst { leadKey(it.track) != prevLead }
            if (idx < 0) idx = 0
            ordered.add(rest.removeAt(idx))
        }
        return ordered
    }

    // -------------------------------------------------------------- entry ---

    /**
     * Build the Home rows from the sections already loaded.
     * [hourOfDay] is 0-23 local time, for the daypart mood boost.
     */
    fun home(
        sections: Map<String, List<Track>>,
        liked: List<Track> = emptyList(),
        recent: List<Track> = emptyList(),
        playlists: List<Playlist> = emptyList(),
        followedArtists: List<String> = emptyList(),
        searchHistory: List<String> = emptyList(), signals: List<Signal> = emptyList(),
        hourOfDay: Int = 12,
        count: Int = 15,
    ): HomeRows {
        if (sections.isEmpty()) return HomeRows(emptyList(), emptyList(), false)
        val profile = buildProfile(liked, recent, playlists, followedArtists, searchHistory)
        val co = buildCoOccurrence(liked, recent, playlists)
        val scored = scoreAll(candidatesOf(sections), profile, co, hourOfDay)
        val usedTitles = HashSet<String>()
        // Made For You leans taste (80/20); a guest gets no such row.
        val madeForYou = if (profile.hasHistory)
            selectDiverse(scored, count, exploreRatio = 0.2, usedTitles)
        else emptyList()
        // Recommended is the broader 70/30 row and never repeats a
        // Made For You title; cold start it is the popularity lanes.
        val recommended = selectDiverse(scored, count, exploreRatio = 0.3, usedTitles)
        val negativeIds = signals.filter { it.type == SignalType.NOT_INTERESTED || it.type == SignalType.EARLY_SKIP }.map { it.track.id }.toSet(); val positive = signals.filter { it.type != SignalType.NOT_INTERESTED && it.type != SignalType.EARLY_SKIP }; val heavyRotation = (positive.map { it.track } + recent + liked).distinctBy { it.id }.take(count); val becauseArtist = (positive.map { it.track.artist } + recent.map { it.artist } + liked.map { it.artist }).filter { it.isNotBlank() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: ""; val becauseYouListened = if (becauseArtist.isBlank()) emptyList() else scored.filter { it.track.artist.contains(becauseArtist, true) && it.track.id !in negativeIds }.take(count); val dailyMix = selectDiverse(scored.filter { it.track.id !in negativeIds }, count, exploreRatio = 0.25, HashSet(usedTitles)); val discover = selectDiverse(scored.filter { it.explore && it.track.id !in negativeIds }, count, exploreRatio = 0.6, HashSet(usedTitles)); return HomeRows(madeForYou, recommended, profile.hasHistory || signals.isNotEmpty(), dailyMix, heavyRotation, becauseYouListened, becauseArtist, discover, discover, scored.filter { it.explore && it.track.id !in negativeIds }.take(count))
    }
}
