package fr.makoff.music.innertubex.extraction

/** Cookie-authenticated client that returns direct audio for age-restricted songs without a PO token. */
internal const val ACCOUNT_TV_PLAYER_ID = "TVHTML5_DOWNGRADED"

private const val TV_PLAYER_VARIANT = "player_ias_tcl.vflset"
private const val TV_SIGNATURE_TIMESTAMP_SUFFIX = 1
private val PLAYER_ID_REGEX = Regex("/s/player/([A-Za-z0-9_-]+)/")

/** The TV client signs media URLs for its own player build, whose cipher differs from the web one. */
internal fun tvPlayerUrl(playerUrl: String): String? =
    PLAYER_ID_REGEX.find(playerUrl)?.let { match ->
        "https://www.youtube.com/s/player/${match.groupValues[1]}/$TV_PLAYER_VARIANT/en_US/base.js"
    }

internal fun isTvPlayerUrl(playerUrl: String): Boolean = "/$TV_PLAYER_VARIANT/" in playerUrl

/** The TV build carries the web timestamp followed by 001. YouTube answers UNPLAYABLE to the plain web value. */
internal fun tvSignatureTimestamp(webSignatureTimestamp: Int?): Int? =
    webSignatureTimestamp?.let { if (it in 10_000..99_999) it * 1_000 + TV_SIGNATURE_TIMESTAMP_SUFFIX else it }
