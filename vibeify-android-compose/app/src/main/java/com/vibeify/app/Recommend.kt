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
 * Score (PDF architecture, established user) =
 *   0.30 content + 0.30 behaviour + 0.20 user-similarity (on-device
 *   collaborative co-occurrence) + 0.10 discovery + 0.10 popularity.
 *  1. Content - taste profile (liked / recent / playlists / followed
 *     artists / search history / recorded signals) matched against the
 *     candidate's artists, similar-artist clusters, language and mood.
 *  2. Behaviour - recorded signal weights (complete +3, like +5,
 *     playlist +6, replay +4, early skip -4, not interested -10;
 *     30-day half-life decay, deduped, capped per track), daypart
 *     mood, repeat-heard and junk-variant penalties, short-clip filter.
 *     Not-interested tracks are excluded outright, never just demoted.
 *  3. User similarity - artist-artist co-occurrence learned from this
 *     user's own playlists, liked set and recent windows, cosine-
 *     normalised. Honest limit: there is no cross-user data in this
 *     app, so this is implicit-feedback CF on-device, not server-side
 *     collaborative filtering. No data is faked.
 *  4. Discovery - novelty gated by similarity: an unknown artist near
 *     the user's taste scores high, a known favourite or a totally
 *     unrelated track scores low; fresh releases get a small lift.
 *  5. Popularity - section position / cross-section presence prior.
 *
 * Weights (points, sum 100) slide with signal strength so cold start
 * leans on popularity instead of breaking: no history = content 15,
 * behaviour 10, user-similarity 0, discovery 10, popularity 65; full
 * history = the PDF 30/30/20/10/10 above. Selection then enforces
 * diversity: max 2 tracks per lead artist, no back-to-back same
 * artist, dedupe by normalised title across rows, taste/explore mix
 * per row (Made For You 80/20, Recommended 70/30, Discover Weekly
 * 30/70). Rows are derived only from sections already loaded plus
 * the local library/signals - no extra API calls. Song radio already
 * exists in the player (PlayerState.startRadio), so it is not
 * duplicated as a Home row.
 *
 * Pure Kotlin with no Android dependencies: [home] takes the hour of
 * day as a parameter so the whole engine is unit-testable as-is.
 */
object Recommend {

    /** One scored candidate with its full score breakdown and reason. */
    data class Scored(
        val track: Track,
        val score: Double,
        val content: Double,
        val collaborative: Double,
        val behaviour: Double,
        val discovery: Double,
        val popularity: Double,
        /** Raw 0..1 discovery / popularity, for row derivation. */
        val discoveryRaw: Double,
        val popularityRaw: Double,
        val reason: String,
        /** true = discovery pick, false = from the user's own taste. */
        val explore: Boolean,
    )

    /** Recorded listening signals (PDF weights). Persisted by the app
     *  per account scope; the engine only reads them. */
    enum class SignalType(val weight: Double) {
        COMPLETE(3.0), LIKE(5.0), PLAYLIST(6.0), REPLAY(4.0),
        EARLY_SKIP(-4.0), NOT_INTERESTED(-10.0),
    }
    data class Signal(val track: Track, val type: SignalType, val atMillis: Long)

    data class HomeRows(
        val madeForYou: List<Scored>,
        val recommended: List<Scored>,
        val discoverWeekly: List<Scored> = emptyList(),
        val dailyMix: List<Scored> = emptyList(),
        val becauseYouListened: List<Scored> = emptyList(),
        /** Seed song title for the Because You Listened heading. */
        val becauseSeedTitle: String = "",
        val hiddenGems: List<Scored> = emptyList(),
        /** The user's own most-replayed songs (from signals only). */
        val heavyRotation: List<Track> = emptyList(),
        /** false for a guest / empty library: personal rows stay hidden. */
        val personalized: Boolean,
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
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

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
    fun normTitle(title: String): String = SongDedupe.normTitle(title)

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
        /** Actual liked / not-interested / recent tracks: exclusion uses
         *  the same-song test, so a different artist's song with the
         *  same title is never hidden by a title-only match. */
        val likedTracks: List<Track>,
        val playlistTitles: Set<String>,
        val recentTracks: List<Track>,
        val notInterestedIds: Set<String>,
        val notInterestedTracks: List<Track>,
        /** Decayed, deduped, per-track capped signal sum by track id. */
        val trackSignal: Map<String, Double>,
        /** Same, aggregated to lead-artist key (capped). */
        val artistSignal: Map<String, Double>,
        /** 0 = cold start, 1 = full history; drives weight reweighting. */
        val strength: Double,
    ) {
        val hasHistory: Boolean get() = strength > 0.0
        val maxWeight: Double get() = topArtists.firstOrNull()?.second ?: 1.0
        val topMood: Mood? get() = moods.entries.filter { it.value > 0.0 }
            .maxByOrNull { it.value }?.key
    }

    /** Dedupe + decay recorded signals. State signals (like / playlist
     *  / not interested) count once per track, latest wins; event
     *  signals (complete / replay / early skip) collapse repeats of
     *  the same track inside 10 minutes (double callbacks, repeat-one
     *  loops) so one listen can never farm weight. 30-day half-life;
     *  anything older than a year is dropped. */
    private fun dedupedSignals(signals: List<Signal>, nowMillis: Long):
        List<Pair<Signal, Double>> {
        val kept = ArrayList<Pair<Signal, Double>>()
        val stateSeen = HashSet<String>()
        val lastEventAt = HashMap<String, Long>()
        for (sig in signals.sortedByDescending { it.atMillis }) {
            if (sig.track.id.isBlank()) continue
            val ageMs = (nowMillis - sig.atMillis).coerceAtLeast(0L)
            if (ageMs > 365L * 24 * 3600 * 1000) continue
            val key = sig.type.name + "|" + sig.track.id
            when (sig.type) {
                SignalType.LIKE, SignalType.PLAYLIST,
                SignalType.NOT_INTERESTED -> if (!stateSeen.add(key)) continue
                else -> {
                    val last = lastEventAt[key]
                    if (last != null && last - sig.atMillis < 10L * 60 * 1000) continue
                    lastEventAt[key] = sig.atMillis
                }
            }
            val decay = 0.5.pow(ageMs / (30.0 * 24 * 3600 * 1000))
            kept.add(sig to sig.type.weight * decay)
        }
        return kept
    }

    private fun buildProfile(
        liked: List<Track>, recent: List<Track>, playlists: List<Playlist>,
        followedArtists: List<String>, searchHistory: List<String>,
        signals: List<Pair<Signal, Double>> = emptyList(),
    ): Profile {
        val weights = HashMap<String, Double>()
        val names = HashMap<String, String>()
        val languages = HashMap<Lang, Double>()
        val moods = HashMap<Mood, Double>()

        fun addArtist(name: String, w: Double) {
            if (w == 0.0) return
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

        // Recorded signals first, capped per track (+15 / -14) so no
        // single song can dominate the profile. Library state below is
        // the proxy for signals recorded before this feature existed
        // (or on another device via cloud sync): liked = like +5,
        // playlist track = playlist +6 (capped per artist), recent =
        // a play with unknown outcome +1.5. Where a recorded signal of
        // the same kind exists for a track, the proxy is skipped.
        val signalByTrack = HashMap<String, Double>()
        val signalTracks = HashMap<String, Track>()
        val signalKinds = HashMap<String, MutableSet<SignalType>>()
        for ((sig, w) in signals) {
            signalByTrack[sig.track.id] = (signalByTrack[sig.track.id] ?: 0.0) + w
            signalTracks[sig.track.id] = sig.track
            signalKinds.getOrPut(sig.track.id) { HashSet() }.add(sig.type)
        }
        val cappedSignal = signalByTrack.mapValues { (_, v) -> v.coerceIn(-14.0, 15.0) }
        val artistSignalRaw = HashMap<String, Double>()
        for ((id, w) in cappedSignal) {
            val t = signalTracks[id] ?: continue
            addTrack(t, w)
            val lead = leadKey(t)
            if (lead.isNotEmpty())
                artistSignalRaw[lead] = (artistSignalRaw[lead] ?: 0.0) + w
        }
        fun hasSignal(id: String, vararg types: SignalType) =
            signalKinds[id]?.any { it in types } == true
        liked.take(300).forEachIndexed { i, t ->
            if (!hasSignal(t.id, SignalType.LIKE)) addTrack(t, 5.0 * 0.995.pow(i)) }
        recent.take(50).forEachIndexed { i, t ->
            if (!hasSignal(t.id, SignalType.COMPLETE, SignalType.REPLAY,
                    SignalType.EARLY_SKIP))
                addTrack(t, 1.5 * 0.93.pow(i)) }
        followedArtists.forEach { name ->
            addArtist(name, 5.0)
            when (CLUSTER_OF[artistKey(name)]?.first) {
                2 -> languages[Lang.PUNJABI] = (languages[Lang.PUNJABI] ?: 0.0) + 2.0
                8, 9 -> languages[Lang.ENGLISH] = (languages[Lang.ENGLISH] ?: 0.0) + 2.0
                10 -> languages[Lang.BHOJPURI] = (languages[Lang.BHOJPURI] ?: 0.0) + 2.0
            }
        }
        // Playlists are real taste (+6), capped at +12 per lead artist
        // so one big playlist cannot drown out likes and listening.
        val playlistWeightByArtist = HashMap<String, Double>()
        var playlistTracks = 0
        // Bounded like the CF baskets: this runs on the main thread while
        // Home composes, and a 100-playlist x 500-track library would
        // otherwise regex-scan 50k tracks and freeze/crash the open.
        for (p in playlists.take(30)) {
            for (t in p.tracks.take(60)) {
                playlistTracks++
                if (hasSignal(t.id, SignalType.PLAYLIST)) continue
                val lead = leadKey(t)
                val used = playlistWeightByArtist[lead] ?: 0.0
                if (used >= 12.0) continue
                val w = min(6.0, 12.0 - used)
                playlistWeightByArtist[lead] = used + w
                addTrack(t, w)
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

        val signalCount = liked.size + recent.size + followedArtists.size * 2 +
            playlistTracks / 4 + searches.size + cappedSignal.size
        val strength = min(1.0, signalCount / 15.0)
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
            topArtists = weights.entries.filter { it.value > 0.0 }
                .map { it.key to it.value }
                .sortedByDescending { it.second }.take(12),
            languages = languages,
            moods = moods,
            likedIds = liked.map { it.id }.toSet(),
            likedTracks = liked.take(300),
            playlistTitles = playlists.take(30)
                .flatMap { p -> p.tracks.take(60).map { normTitle(it.title) } }.toSet(),
            recentTracks = recent.take(50),
            notInterestedIds = signals.filter {
                it.first.type == SignalType.NOT_INTERESTED }
                .map { it.first.track.id }.toSet(),
            notInterestedTracks = signals.filter {
                it.first.type == SignalType.NOT_INTERESTED }
                .map { it.first.track }, 
            trackSignal = cappedSignal,
            artistSignal = artistSignalRaw.mapValues {
                it.value.coerceIn(-20.0, 20.0) },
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
        val out = ArrayList<Candidate>()
        // Bucket by title token so same-song lookup is not O(n^2)
        // over ~900 section tracks.
        val buckets = HashMap<String, MutableList<Int>>()
        fun bucketKeys(t: Track): List<String> =
            SongDedupe.normTitle(t.title).split(' ').filter { it.isNotEmpty() }
                .flatMap { if (it.length >= 5) listOf(it, "#" + it.take(4)) else listOf(it) }
        for ((title, tracks) in sections) {
            val seenInSection = HashSet<Int>()
            tracks.forEachIndexed { pos, t ->
                if (t.id.isBlank() || t.title.isBlank()) return@forEachIndexed
                val cand = HashSet<Int>()
                for (k in bucketKeys(t)) buckets[k]?.let { cand.addAll(it) }
                val at = cand.firstOrNull {
                    SongDedupe.sameSong(out[it].track, t) } ?: -1
                if (at < 0) {
                    out.add(Candidate(t, pos, 1,
                        title.contains("Trending", true) || title.contains("Popular", true),
                        title.contains("New", true)))
                    seenInSection.add(out.size - 1)
                    for (k in bucketKeys(t))
                        buckets.getOrPut(k) { mutableListOf() }.add(out.size - 1)
                } else {
                    val existing = out[at]
                    if (seenInSection.add(at)) existing.pools++
                    existing.bestPos = min(existing.bestPos, pos)
                    existing.trending = existing.trending ||
                        title.contains("Trending", true) || title.contains("Popular", true)
                    existing.freshSection = existing.freshSection ||
                        title.contains("New", true)
                    if ((t.duration >= 100 && existing.track.duration < 100) ||
                        (existing.track.art.isBlank() && t.art.isNotBlank()))
                        existing.track = t
                }
            }
        }
        return out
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
        // PDF weights at full history: content 30 / behaviour 30 /
        // user-similarity 20 / discovery 10 / popularity 10. Cold
        // start (s = 0) leans on popularity instead: 15/10/0/10/65.
        val wContent = 15.0 + 15.0 * s
        val wBehaviour = 10.0 + 20.0 * s
        val wCf = 20.0 * s
        val wDiscovery = 10.0
        val wPopularity = 65.0 - 55.0 * s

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
            // Already liked: never recommend it back. Not interested:
            // excluded outright (PDF -10 plus hard exclusion).
            if (t.id in profile.likedIds ||
                profile.likedTracks.any { SongDedupe.sameSong(it, t) }) continue
            if (t.id in profile.notInterestedIds ||
                profile.notInterestedTracks.any { SongDedupe.sameSong(it, t) }) continue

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
            val langShare = ((profile.languages[detectLanguage(t)] ?: 0.0) / totalLang)
                .coerceIn(0.0, 1.0)
            val trackMoods = detectMoods(t)
            val moodShare = (trackMoods.maxOfOrNull {
                (profile.moods[it] ?: 0.0) / totalMood } ?: 0.0).coerceIn(0.0, 1.0)
            affinity = affinity.coerceIn(0.0, 1.0)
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

            // --- behaviour (0..1, centred at 0.5): recorded signals
            // for this track/artist, daypart/fresh boosts, repeat and
            // junk penalties.
            val trackSig = ((profile.trackSignal[t.id] ?: 0.0) / 15.0)
                .coerceIn(-1.0, 1.0)
            val artistSig = ((profile.artistSignal[lead] ?: 0.0) / 20.0)
                .coerceIn(-1.0, 1.0)
            var behaviourRaw = 0.5 + trackSig * 0.28 + artistSig * 0.18
            if (trackMoods.any { it in daypart }) behaviourRaw += 0.12
            if (FRESH_TITLE.containsMatchIn(t.title)) behaviourRaw += 0.05
            if (JUNK_TITLE.containsMatchIn(t.title)) behaviourRaw -= 0.45
            if (t.duration in 1 until 100) behaviourRaw -= 0.4
            if (t.art.isBlank()) behaviourRaw -= 0.05
            // Repeat-heard: the app stores recent deduped by id, so
            // recency position is the repeat proxy (heard just now =
            // strongest penalty, fading down the list). Recorded
            // replay/complete signals above carry the positive side.
            val recentPos = profile.recentTracks.indexOfFirst {
                it.id == t.id || SongDedupe.sameSong(it, t) }
                .takeIf { it >= 0 }
            if (recentPos != null) behaviourRaw -= 0.3 * 0.85.pow(recentPos)
            // Already saved in a playlist: known, not a discovery.
            val known = titleKey in profile.playlistTitles || recentPos != null
            if (titleKey in profile.playlistTitles) behaviourRaw -= 0.18
            behaviourRaw = behaviourRaw.coerceIn(0.0, 1.0)

            // --- popularity prior: early section position + surfaced by
            // several sections + trending/new section membership.
            val popularityRaw = min(1.0,
                max(0.0, 1.0 - c.bestPos / 18.0) * 0.62 +
                    min(1.0, (c.pools - 1) / 3.0) * 0.28 +
                    (if (c.trending) 0.15 else 0.0) +
                    (if (c.freshSection) 0.10 else 0.0))

            // --- discovery: novelty gated by similarity to taste, so
            // an unknown-but-nearby artist beats both a known
            // favourite and a totally unrelated track.
            val novelty = 1.0 - affinity
            val gate = max(max(similar, cfRaw),
                max(langShare, moodShare) * 0.4)
            var discoveryRaw = 0.65 * novelty * gate +
                (1.0 - popularityRaw) * 0.2 * novelty
            if (c.freshSection) discoveryRaw += 0.15 * novelty
            if (c.trending) discoveryRaw -= 0.05
            if (known) discoveryRaw *= 0.3
            discoveryRaw = discoveryRaw.coerceIn(0.0, 1.0)

            val topMood = profile.topMood
            val content = wContent * contentRaw
            val collaborative = wCf * cfRaw
            val behaviour = wBehaviour * behaviourRaw
            val discovery = wDiscovery * discoveryRaw
            val popularity = wPopularity * popularityRaw
            val reason = when {
                affinity >= 0.25 -> "Because you like $affinityName"
                cfRaw >= 0.35 -> "Fans of your favourites play this"
                similar >= 0.25 && similarTo.isNotEmpty() -> "Similar to $similarTo"
                profile.hasHistory && topMood != null && topMood in trackMoods ->
                    "For your ${topMood.name.lowercase()} mood"
                discoveryRaw >= 0.45 -> "A discovery for you"
                c.trending -> "Trending now"
                c.freshSection -> "New release pick"
                profile.hasHistory -> "New for you"
                else -> "Popular right now"
            }
            out.add(Scored(
                track = t,
                score = content + collaborative + behaviour + discovery + popularity,
                content = content,
                collaborative = collaborative,
                behaviour = behaviour,
                discovery = discovery,
                popularity = popularity,
                discoveryRaw = discoveryRaw,
                popularityRaw = popularityRaw,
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
        usedTracks: MutableList<Track>,
        scoreOf: (Scored) -> Double = { it.score },
    ): List<Scored> {
        val sorted = scored.sortedByDescending(scoreOf)
        val exploreTarget = (count * exploreRatio).roundToInt()
        val picked = ArrayList<Scored>(count)
        val perArtist = HashMap<String, Int>()
        var explorePicked = 0

        fun tryPick(r: Scored, respectMix: Boolean, respectCap: Boolean): Boolean {
            // Same-song against every earlier row, not title-only: a
            // different artist's same-title song may still appear.
            if (usedTracks.any { SongDedupe.sameSong(it, r.track) }) return false
            if (picked.any { SongDedupe.sameSong(it.track, r.track) }) return false
            val lead = leadKey(r.track)
            if (respectCap && (perArtist[lead] ?: 0) >= 2) return false
            if (respectMix) {
                if (r.explore && explorePicked >= exploreTarget) return false
                if (!r.explore && picked.size - explorePicked >= count - exploreTarget)
                    return false
            }
            picked.add(r)
            usedTracks.add(r.track)
            perArtist[lead] = (perArtist[lead] ?: 0) + 1
            if (r.explore) explorePicked++
            return true
        }
        // MMR ranking: greedy relevance minus redundancy (same artist /
        // language / mood / artwork as already picked), lambda 0.82.
        val pool = sorted.take(maxOf(count * 6, 60)).toMutableList()
        while (picked.size < count && pool.isNotEmpty()) {
            var bestIdx = 0; var bestVal = Double.NEGATIVE_INFINITY
            pool.forEachIndexed { i, r ->
                var red = 0.0
                for (x in picked) {
                    if (leadKey(x.track) == leadKey(r.track)) red += 26.0
                    if (detectLanguage(x.track) == detectLanguage(r.track)) red += 4.0
                    if (detectMoods(r.track).any { it in detectMoods(x.track) }) red += 5.0
                    if (r.track.art.isNotEmpty() && x.track.art == r.track.art) red += 18.0
                }
                if (picked.isNotEmpty()) red = minOf(60.0, red / kotlin.math.sqrt(picked.size.toDouble()))
                val v = 0.82 * scoreOf(r) - 0.18 * red * 2.2
                if (v > bestVal) { bestVal = v; bestIdx = i }
            }
            val r = pool.removeAt(bestIdx)
            tryPick(r, true, true)
        }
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

    /** Deterministic 0..1 jitter per track per period, so Discover
     *  Weekly is stable within a week and Daily Mix within a day
     *  without any server playlist or stored state. */
    private fun periodJitter(trackId: String, period: Long): Double {
        var h = period * 2654435761L
        for (ch in trackId) h = h * 31 + ch.code
        return ((h and 0xFFFFL) / 65535.0)
    }

    /**
     * Build the Home rows from the sections already loaded.
     * [hourOfDay] is 0-23 local time, for the daypart mood boost.
     * [nowMillis] drives signal decay and the daily/weekly seeds.
     * Personal rows need history; a cold-start guest gets only the
     * popularity-leaning Recommended row.
     */
    fun home(
        sections: Map<String, List<Track>>,
        liked: List<Track> = emptyList(),
        recent: List<Track> = emptyList(),
        playlists: List<Playlist> = emptyList(),
        followedArtists: List<String> = emptyList(),
        searchHistory: List<String> = emptyList(),
        signals: List<Signal> = emptyList(),
        hourOfDay: Int = 12,
        nowMillis: Long = System.currentTimeMillis(),
        count: Int = 15,
    ): HomeRows {
        if (sections.isEmpty()) return HomeRows(emptyList(), emptyList(),
            personalized = false)
        val decayed = dedupedSignals(signals, nowMillis)
        val profile = buildProfile(liked, recent, playlists, followedArtists,
            searchHistory, decayed)
        val co = buildCoOccurrence(liked, recent, playlists)
        val scored = scoreAll(candidatesOf(sections), profile, co, hourOfDay)
        val usedTracks = ArrayList<Track>()
        // Made For You leans taste (80/20); a guest gets no such row.
        val madeForYou = if (profile.hasHistory)
            selectDiverse(scored, count, exploreRatio = 0.2, usedTracks)
        else emptyList()
        // Recommended is the broader 70/30 row and never repeats a
        // Made For You title; cold start it is the popularity lanes.
        val recommended = selectDiverse(scored, count, exploreRatio = 0.3, usedTracks)
        if (!profile.hasHistory)
            return HomeRows(madeForYou, recommended, personalized = false)

        // Extra personal rows, each deduped against every row above
        // and shown only when at least 4 real picks exist, so a thin
        // candidate pool never produces a fake-looking row.
        // A discarded thin row must not consume titles from later rows.
        fun row(build: () -> List<Scored>): List<Scored> {
            val before = ArrayList(usedTracks)
            val picks = build()
            if (picks.size >= 4) return picks
            usedTracks.clear(); usedTracks.addAll(before)
            return emptyList()
        }
        val day = nowMillis / (24L * 3600 * 1000)
        val week = day / 7

        // Because You Listened: same artist / same similar-artist
        // cluster as the most recent (else most liked) seed song.
        val seed = recent.firstOrNull() ?: liked.firstOrNull()
        var because: List<Scored> = emptyList()
        if (seed != null) {
            usedTracks.add(seed)
            val seedLead = leadKey(seed)
            val seedCluster = CLUSTER_OF[seedLead]?.first
            val near = scored.filter { r ->
                val lead = leadKey(r.track)
                lead == seedLead ||
                    (seedCluster != null && CLUSTER_OF[lead]?.first == seedCluster)
            }
            because = row { selectDiverse(near, 10, exploreRatio = 0.3,
                usedTracks) { r ->
                r.score + if (leadKey(r.track) == seedLead) 12.0 else 0.0 } }
        }
        // Discover Weekly: discovery-heavy (30/70), stable for a week.
        val discoverWeekly = row { selectDiverse(scored, 10,
            exploreRatio = 0.7, usedTracks) { r ->
            r.score + 25.0 * r.discoveryRaw +
                6.0 * periodJitter(r.track.id, week) } }
        // Daily Mix: taste-leaning with the daypart behaviour already
        // in the score, stable for a day.
        val dailyMix = row { selectDiverse(scored, 10,
            exploreRatio = 0.3, usedTracks) { r ->
            r.score + 8.0 * periodJitter(r.track.id, day) } }
        // Hidden Gems: low popularity, real discovery value. Filtered
        // first so the row can never fill up with chart tracks.
        val gems = scored.filter {
            it.popularityRaw <= 0.5 && it.discoveryRaw >= 0.25 }
        val hiddenGems = if (gems.size < 4) emptyList()
            else row { selectDiverse(gems, 10, exploreRatio = 0.8,
                usedTracks) { r ->
                r.score + 30.0 * r.discoveryRaw - 20.0 * r.popularityRaw } }

        // Heavy Rotation: the user's own songs by decayed complete /
        // replay count from recorded signals only (recent alone has
        // no play counts, so nothing is invented for older history).
        // Not-interested songs are excluded here too.
        val plays = HashMap<String, Double>()
        val playTracks = HashMap<String, Track>()
        for ((sig, w) in decayed) {
            val units = when (sig.type) {
                SignalType.COMPLETE -> w / SignalType.COMPLETE.weight
                SignalType.REPLAY -> w / SignalType.REPLAY.weight * 1.33
                else -> continue
            }
            plays[sig.track.id] = (plays[sig.track.id] ?: 0.0) + units
            playTracks[sig.track.id] = sig.track
        }
        val likedIds = liked.map { it.id }.toSet()
        val heavyRotation = plays.entries
            .filter { (id, n) -> n >= 1.8 || (n >= 0.9 && id in likedIds) }
            .filter { (id, _) -> id !in profile.notInterestedIds }
            .sortedByDescending { it.value }
            .mapNotNull { playTracks[it.key] }
            .let { SongDedupe.dedupe(it) }
            .take(10)
            .let { if (it.size >= 3) it else emptyList() }

        return HomeRows(
            madeForYou = madeForYou,
            recommended = recommended,
            discoverWeekly = discoverWeekly,
            dailyMix = dailyMix,
            becauseYouListened = because,
            becauseSeedTitle = if (because.isNotEmpty())
                seed?.title.orEmpty() else "",
            hiddenGems = hiddenGems,
            heavyRotation = heavyRotation,
            personalized = true,
        )
    }

}
