package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.SongItem
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** How close a result is to a file; [exact] when nothing but the spelling differs. */
internal data class SongScore(val song: SongItem, val score: Double, val exact: Boolean, val artistNamed: Boolean)

/**
 * Compares what a file says about itself (tags, name, folders) with a result of YouTube Music, like a person would:
 * the order of the words, accents, small typing mistakes and packaging do not matter; another artist, another
 * version, another part number or another length does.
 */
internal class SongClues(private val file: AudioCopy) {
    private val stem = file.name.substringBeforeLast('.')
    private val tagArtist = file.artist?.takeIf { it.isNotBlank() && it.lowercase() !in UNKNOWN_ARTISTS && it != SHARED_ALBUM_ARTIST }
    private val tagArtists = artistWords(tagArtist.orEmpty())
    private val tagTitle = file.title.takeIf { it.isNotBlank() && it != stem && !(isMeaningless(it) && (tagArtist == null || it.any(Char::isDigit))) }
    private val folders = file.folder.split('/').takeLast(2).filter { it.lowercase() !in COMMON_FOLDERS }

    /** The identifier that yt-dlp and similar tools leave in the name. */
    val videoId: String? = NAMED_ID.find(stem)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    private val readings: List<Reading> = buildList {
        tagTitle?.let {
            add(reading(it))
            tagArtist?.let { artist -> add(reading("$artist - $it")) }
        }
        if (!isMeaningless(stem)) {
            val name = cleanName(stem)
            add(reading(name))
            // "Artist - Album - 05 - Title"
            ends(name)?.let { add(reading(it)) }
            name.split(SEPARATOR).takeIf { it.size > 2 }?.let { add(reading(it.takeLast(2).joinToString(" - "))) }
        }
    }.distinct()

    /** True when neither the tags nor the name say which song it is. */
    val isSilent: Boolean get() = readings.none { it.words.isNotEmpty() }

    /** The artist and the title of a name that also has an album or numbers in the middle. */
    private fun ends(name: String): String? {
        val parts = name.split(SEPARATOR)
        val named = parts.map { it.trim() }.filter { part -> part.any { !it.isDigit() } }
        return if (parts.size > 2 && named.size > 1) "${named.first()} - ${named.last()}" else null
    }

    /** Searches to try one after the other, the most precise first. */
    fun queries(): List<String> {
        val name = if (isMeaningless(stem)) null else cleanName(stem).let { it.replace(TOOL_NOISE, " ").ifBlank { it } }
        val mainArtist = tagArtist?.split(ARTIST_LIST)?.firstOrNull()?.trim()
        val title = tagTitle?.let { it.replace(TOOL_NOISE, " ").ifBlank { it } }
        val short = (title ?: name)?.replace(FEATURED_NAMES, " ")?.replace(IN_BRACKETS, " ")?.takeIf { it.isNotBlank() }
        return listOfNotNull(
            title?.let { listOfNotNull(tagArtist, it).joinToString(" ") },
            name?.let { if (title == null) listOfNotNull(tagArtist, it).joinToString(" ") else it },
            name?.let(::ends),
            short?.let { listOfNotNull(mainArtist, it).joinToString(" ") },
            short?.takeIf { tagArtist == null }?.let { (folders + it).joinToString(" ") },
        ).map { it.replace(EMPTY_BRACKETS, " ").replace(SPACES, " ").trim(' ', '-', '_').take(200) }.filter { it.isNotBlank() }
            .distinctBy { words(it).sorted() }
    }

    fun score(song: SongItem): SongScore? = score(KnownSong(song))

    fun score(known: KnownSong): SongScore? {
        val song = known.song
        if (song.isEpisode || !FolderAudioDownloads.videoId.matches(song.id)) return null
        val gap = abs((song.duration ?: return null) * 1000L - file.durationMs)
        if (gap > CLOSE_GAP_MS) return null
        if (song.id == videoId) return SongScore(song, 2.0, exact = true, artistNamed = true)
        return known.readings.flatMap { found -> readings.mapNotNull { compare(it, found, song, gap) } }
            .maxWithOrNull(compareBy({ it.exact }, { it.score }))
    }

    private fun compare(wanted: Reading, found: SongReading, song: SongItem, gap: Long): SongScore? {
        if (wanted.versions != found.versions) return null
        val names = found.artists.filter { it.isNotEmpty() }
        val inText = names.filter { artist -> covered(artist, wanted.words) >= SAME }
        val byTag = tagArtists.any { artist -> names.any { covered(artist, it) >= SAME || covered(it, artist) >= SAME } || covered(artist, found.words) >= SAME }
        val byFolder = tagArtist == null && folders.any { folder -> names.any { it == words(folder) } }
        val named = inText.isNotEmpty() || byTag || byFolder
        // Without the singers, both sides must leave the same title.
        val singers = (if (inText.isNotEmpty() || byTag) tagArtists else emptyList()) + inText + found.guests
        val left = removeOnce(wanted.words, singers.sortedByDescending { it.size })
        val title = max(
            if (left.isEmpty()) 0.0 else likeness(left, found.words),
            // A video named "Artist Title" by its own artist.
            if (found.words.any { word -> names.none { word in it } }) likeness(wanted.words, found.words) else
                if (wanted.words.sorted() == found.words.sorted()) 1.0 else 0.0,
        )
        val contradicted = !named && tagArtist != null
        val enough = when {
            named -> title >= CLOSE_TITLE
            contradicted -> title >= SAME_TITLE && found.words.size >= 3 && gap <= NAMED_GAP_MS
            else -> title >= SAME && gap <= UNNAMED_GAP_MS
        }
        if (!enough) return null
        val nearness = 1 - gap / CLOSE_GAP_MS.toDouble()
        val score = title * 0.6 + (if (named) 0.25 else 0.0) + nearness * 0.15 - if (wanted.editions == found.editions) 0.0 else 0.05
        // "Nights" and "Lights" differ by one letter too.
        val spelled = title == 1.0 || title >= SAME_TITLE && found.words.size > 1
        return SongScore(song, score, spelled && gap <= NAMED_GAP_MS && wanted.editions == found.editions, named)
    }
}

/** Versions named by the tags or the file name, and by a result: both must agree, whatever was heard. */
internal fun fileVersions(file: AudioCopy): Set<String> =
    listOf(file.title, cleanName(file.name.substringBeforeLast('.'))).flatMap { text -> reading(text).versions }.filter { it in VERSIONS.values }.toSet()

internal fun songVersions(song: SongItem): Set<String> = reading(song.title).versions.filter { it in VERSIONS.values }.toSet()

/** Words of a title, without packaging; versions and part numbers are kept apart since they name another recording. */
internal data class Reading(val words: List<String>, val versions: Set<String>, val editions: Set<String>)

/** A song read once, to compare it with many files. */
internal class KnownSong(val song: SongItem) {
    val readings: List<SongReading> by lazy { songReadings(song) }
}

internal class SongReading(text: Reading, val artists: List<List<String>>, val guests: List<List<String>>) {
    val words = text.words
    val versions = text.versions
    val editions = text.editions
}

private fun songReadings(song: SongItem): List<SongReading> {
    val artists = song.artists.flatMap { artistWords(it.name) }
    val guests = FEATURED_NAMES.findAll(song.title).flatMap { artistWords(it.value.replace(FEATURED_WORD, " ")) }.toList()
    fun of(title: String, others: List<List<String>> = emptyList()) =
        reading(title).takeIf { it.words.isNotEmpty() }?.let { SongReading(it, artists + others, guests) }
    // Fan uploads: the channel is the artist and the title says "Artist - Title", or the opposite.
    val parts = song.title.split(SEPARATOR, limit = 2).map { it.trim() }.filter { it.isNotBlank() }
    return listOfNotNull(of(song.title)) + if (parts.size < 2) emptyList() else
        listOfNotNull(of(parts[1], artistWords(parts[0])), of(parts[0], artistWords(parts[1])))
}

private fun reading(text: String): Reading {
    val clean = decode(text).replace(FEATURED_NAMES, " ").replace(PRODUCER, " ").replace(TOOL_NOISE, " ").replace(YEAR_IN_BRACKETS, " ")
    val all = words(clean).ifEmpty { words(text) }.map { NUMBERS[it] ?: it }
    val versions = all.mapNotNull { VERSIONS[it] }.toMutableSet()
    if ("slowed" in versions) versions -= "reverb"
    val editions = all.filter { it in EDITIONS }.toSet()
    val packaging = EMPTY_WORDS + EDITIONS
    val title = all.filter { it !in packaging }.ifEmpty { all }
    // Numbers must be the same on both sides: "Song 2" is not "Song".
    versions += title.filter { word -> word.all(Char::isDigit) }.map { it.trimStart('0') }
    return Reading(title, versions, editions)
}

private fun cleanName(stem: String) = decode(stem).replace(NAMED_ID, "").replace(COPY_NUMBER, "").replace('_', ' ')
    .replace(TRACK_NUMBER, "").replace(LEADING_ZERO, "").trim()

private fun decode(text: String) = text.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", " ").replace("%20", " ")

/** Names given by recorders, messaging apps and CD rips say nothing about the song. */
internal fun isMeaningless(name: String): Boolean = MEANINGLESS.matches(name.trim()) || name.none { it.isLetter() }

internal fun words(text: String): List<String> {
    val stylised = text.replace(DOLLAR, "s").replace(BANG, "i").map { LETTERS[it] ?: it.toString() }.joinToString("")
    return Normalizer.normalize(stylised, Normalizer.Form.NFKD).replace(MARKS, "").lowercase().replace(APOSTROPHES, "")
        .replace(NOT_WORDS, " ").split(' ').filter { word -> word.any { it != '*' } && word !in JOINING }
}

private fun artistWords(names: String): List<List<String>> = names.replace(TOPIC_CHANNEL, "").split(ARTIST_LIST)
    .map { name -> words(name).map { if (it.length > 4) it.removeSuffix("vevo") else it }.filter { it !in CHANNEL_WORDS } }.filter { it.isNotEmpty() }

private fun removeOnce(words: List<String>, names: List<List<String>>): List<String> {
    val left = words.toMutableList()
    for (name in names) if (covered(name, left) >= SAME) {
        val joined = name.joinToString("")
        val pair = (1 until left.size).firstOrNull { name.size == 1 && left[it - 1] + left[it] == joined }
        if (name.size > 1 && left.remove(joined)) continue
        if (pair != null) {
            repeat(2) { left.removeAt(pair - 1) }
            continue
        }
        for (word in name) {
            val index = left.indices.maxByOrNull { sameWord(word, left[it]) } ?: break
            if (sameWord(word, left[index]) > 0) left.removeAt(index)
        }
    }
    return left
}

private fun weight(word: String) = if (word in SMALL_WORDS) 0.5 else word.length.coerceIn(1, 8).toDouble()

/** Share of [words] found in [text], or 1 when they are only cut differently. */
private fun covered(words: List<String>, text: List<String>): Double {
    val total = words.sumOf(::weight)
    if (total == 0.0) return 0.0
    val found = words.sumOf { word -> weight(word) * (text.maxOfOrNull { sameWord(word, it) } ?: 0.0) } / total
    if (found >= SAME) return found
    val joined = words.joinToString("")
    return if (joined.length >= 4 && (joined in text || words.size == 1 && text.zipWithNext().any { (a, b) -> a + b == joined })) 1.0 else found
}

private fun likeness(one: List<String>, other: List<String>): Double {
    val precision = covered(one, other)
    val recall = covered(other, one)
    val byWords = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
    // "Im Sippin Tea In Yo Hood" and "ImSippinTeaInYoHood"
    return max(byWords, sameText(one.joinToString(""), other.joinToString("")))
}

private fun sameText(one: String, other: String): Double {
    if (one == other) return 1.0
    val longest = max(one.length, other.length)
    if (min(one.length, other.length) < 6 || one.filter(Char::isDigit) != other.filter(Char::isDigit)) return 0.0
    val like = 1 - distance(one, other, longest / 6) / longest.toDouble()
    return if (like >= 0.85) like else 0.0
}

/** 1 for the same word, a little less for a typing mistake or a censored letter, 0 otherwise. */
internal fun sameWord(one: String, other: String): Double {
    if (one == other) return 1.0
    if ('*' in one || '*' in other) return if (isCensored(one, other) || isCensored(other, one)) 0.95 else 0.0
    val shortest = min(one.length, other.length)
    if (shortest < 4 || shortest == 4 && one.length == other.length || one.any(Char::isDigit) || other.any(Char::isDigit)) return 0.0
    val allowed = if (shortest >= 8) 2 else 1
    return when (distance(one, other, allowed)) {
        1 -> 0.93
        2 -> if (allowed == 2) 0.88 else 0.0
        else -> 0.0
    }
}

private fun isCensored(hidden: String, word: String) =
    '*' in hidden && hidden.first() != '*' && Regex(hidden.split(Regex("\\*+")).joinToString(".{1,4}") { Regex.escape(it) }).matches(word)

/** Letters to add, remove, change or swap; more than [limit] is only known as limit + 1. */
private fun distance(one: String, other: String, limit: Int): Int {
    if (abs(one.length - other.length) > limit) return limit + 1
    var beforeLast = IntArray(other.length + 1)
    var last = IntArray(other.length + 1) { it }
    for (i in 1..one.length) {
        val row = IntArray(other.length + 1)
        row[0] = i
        for (j in 1..other.length) {
            row[j] = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (one[i - 1] == other[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && one[i - 1] == other[j - 2] && one[i - 2] == other[j - 1]) row[j] = min(row[j], beforeLast[j - 2] + 1)
        }
        if (row.min() > limit) return limit + 1
        beforeLast = last
        last = row
    }
    return min(last[other.length], limit + 1)
}

internal const val CLOSE_GAP_MS = 10_000L
private const val UNNAMED_GAP_MS = 5_000L
private const val NAMED_GAP_MS = 2_500L
private const val CLOSE_TITLE = 0.72
private const val SAME = 0.88
private const val SAME_TITLE = 0.93

private val UNKNOWN_ARTISTS = setOf("<unknown>", "unknown", "unknown artist", "artiste inconnu", "inconnu", "various artists", "various", "va", "youtube")
private val COMMON_FOLDERS = setOf("music", "musique", "musiques", "musics", "download", "downloads", "téléchargements", "telechargements", "audio", "audios",
    "songs", "sons", "mp3", "media", "sdcard", "documents", "snaptube", "snaptube audio", "vidmate", "telegram", "telegram audio", "whatsapp audio",
    "bluetooth", "movies", "video", "videos", "playlist", "playlists", "albums", "metrolist", "")
private val MEANINGLESS = Regex("(?:<?unknown>?|inconnu|track|piste|recording|enregistrement|aud|ptt|videoplayback|new recording|sans titre|untitled)(?:[\\s._()-]*(?:\\d+|wa\\d+|copy|copie))*|" +
    "(?:titre|title|audio|song|son|music|musique|record|voice|download|file)(?:[\\s._()-]*(?:\\d+|wa\\d+|copy|copie))+", RegexOption.IGNORE_CASE)
private val NAMED_ID = Regex("\\s*[\\[(]([A-Za-z0-9_-]{11})[\\])]$|-((?=[A-Za-z0-9_-]*[a-z])(?=[A-Za-z0-9_-]*[A-Z])(?=[A-Za-z0-9_-]*\\d)[A-Za-z0-9_-]{11})$")
private val SEPARATOR = Regex("\\s+[-–—|~•:]+\\s+|\\s*[|•]\\s*|:\\s+|\\s[-–—](?=\\S)|(?<=\\S)[-–—]\\s")
private val LEADING_ZERO = Regex("^0\\d\\s+")
private val ARTIST_LIST = Regex("[,;/]|\\s*&\\s*|\\s(?:feat|ft|featuring|avec|with|vs)\\b\\.?|\\s(?:x|et|and)\\s", RegexOption.IGNORE_CASE)
private val FEATURED_WORD = Regex("^[\\s(\\[]*(?:feat|ft|featuring|avec|with)\\b\\.?|[)\\]]$", RegexOption.IGNORE_CASE)
private val FEATURED_NAMES = Regex("[(\\[]\\s*(?:feat|ft|featuring|avec|with)\\b[^)\\]]*[)\\]]|\\s(?:feat|ft|featuring)\\b\\.?\\s.*?(?=\\s[-–—]\\s|[(\\[]|$)", RegexOption.IGNORE_CASE)
private val PRODUCER = Regex("[(\\[]\\s*(?:prod|produced)\\b[^)\\]]*[)\\]]|\\sprod(?:uced)?\\b\\.?\\s.*?(?=\\s[-–—]\\s|[(\\[]|$)", RegexOption.IGNORE_CASE)
private val YEAR_IN_BRACKETS = Regex("[(\\[]\\s*(?:19|20)\\d\\d\\s*[)\\]]")
private val IN_BRACKETS = Regex("[(\\[][^()\\[\\]]*[)\\]]")
private val EMPTY_BRACKETS = Regex("[(\\[]\\s*[)\\]]")
private val SPACES = Regex("\\s+")
internal val TOOL_NOISE = Regex("\\b[\\w-]+\\.(?:com|net|org|cc|io|is|me|info|ru|to|app)\\b|\\bspotdown\\b|[(\\[]?\\b(?:mp3|m4a|aac)?[_\\s]?\\d{2,3}\\s?k(?:bps|bit/s)?\\b[)\\]]?|" +
    "[(\\[][^()\\[\\]]*\\b(?:official|officiel|officielle|audio|video|vidéo|lyrics?|paroles|clip|visuali[sz]er)\\b[^()\\[\\]]*[)\\]]", RegexOption.IGNORE_CASE)
private val DOLLAR = Regex("\\$(?=\\p{L})|(?<=\\p{L})\\$")
private val BANG = Regex("(?<=\\p{L})!(?=\\p{L})")
private val LETTERS = mapOf('œ' to "oe", 'Œ' to "oe", 'æ' to "ae", 'Æ' to "ae", 'ø' to "o", 'Ø' to "o", 'ł' to "l", 'Ł' to "l", 'đ' to "d", 'Đ' to "d",
    'ß' to "ss", 'ı' to "i", '@' to "a", '&' to " and ", '＊' to "*")
private val MARKS = Regex("\\p{M}+")
private val APOSTROPHES = Regex("['’‘`´ʼ]")
private val NOT_WORDS = Regex("[^\\p{L}\\p{N}*]+")
private val TOPIC_CHANNEL = Regex("\\s+-\\s+Topic$", RegexOption.IGNORE_CASE)
private val CHANNEL_WORDS = setOf("official", "officiel", "officielle", "music", "channel", "vevo")
private val JOINING = setOf("and", "et", "by", "x", "feat", "ft", "featuring", "prod")
private val SMALL_WORDS = setOf("the", "a", "an", "of", "to", "in", "on", "le", "la", "les", "l", "un", "une", "de", "du", "des", "d", "my", "el", "los")
private val EMPTY_WORDS = setOf("official", "officiel", "officielle", "audio", "video", "lyrics", "lyric", "paroles", "clip", "visualizer", "visualiser", "hd", "hq",
    "4k", "mv", "explicit", "clean", "unreleased", "leaked", "leak", "cdq", "og", "mp3", "m4a", "version", "music", "topic")
private val EDITIONS = setOf("remaster", "remastered", "radio", "edit", "single", "original", "mix", "deluxe", "bonus", "album")
private val NUMBERS = mapOf("ii" to "2", "iii" to "3", "iv" to "4", "pt" to "part", "partie" to "part", "vol" to "volume")
private val VERSIONS = mapOf("live" to "live", "remix" to "remix", "remixed" to "remix", "rmx" to "remix", "acoustic" to "acoustic", "acoustique" to "acoustic",
    "instrumental" to "instrumental", "instru" to "instrumental", "karaoke" to "karaoke", "cover" to "cover", "slowed" to "slowed", "sped" to "fast",
    "nightcore" to "fast", "reverb" to "reverb", "demo" to "demo", "extended" to "extended", "acapella" to "acapella", "8d" to "8d", "bass" to "bass",
    "boosted" to "bass", "freestyle" to "freestyle", "snippet" to "snippet", "reprise" to "reprise", "mashup" to "mashup", "interlude" to "interlude",
    "intro" to "intro", "outro" to "outro", "skit" to "skit")
