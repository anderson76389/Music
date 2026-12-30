package fr.makoff.music.utils

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for YouTube Music, with one Google account that has two channels. */
internal class FakeYouTubeMusic {
    class Entry(val id: String, val setVideoId: String)
    class Playlist(var title: String, val own: Boolean, val songs: MutableList<Entry> = mutableListOf())
    class Channel {
        val likes = CopyOnWriteArrayList<String>()
        val playlists = LinkedHashMap<String, Playlist>()
        val albums = CopyOnWriteArrayList<String>()
        val artists = CopyOnWriteArrayList<String>()
        val pages = LinkedHashMap<String, List<String>>()
    }
    enum class LostPage { REFUSED, SIGNED_OUT, WITHOUT_CONTENT, WITHOUT_ROWS }

    val main = Channel()
    val other = Channel()
    val requests = CopyOnWriteArrayList<String>()
    var signedOut = false
    var offline = false
    var refusedPlaylist = ""
    var hiddenLikes = 0
    var ignoreUnlikes = false
    var pageSize = 1000
    /** How the last page of every list fails, if it does. */
    var lostPage: LostPage? = null
    private var added = 0

    fun client() = HttpClient(
        MockEngine { request ->
            if (offline) throw IOException("offline")
            val path = request.url.encodedPath.substringAfter("/v1/")
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val user = body["context"]?.jsonObject?.get("user")?.jsonObject?.get("onBehalfOfUser")?.jsonPrimitive?.content
            val channel = if (user == OTHER) other else main
            val continuation = body["continuation"]?.jsonPrimitive?.content
            val answer = when {
                path == "account/accounts_list" -> accountsList(user)
                path == "account/account_menu" -> accountMenu(if (user == OTHER) "Other channel" else "Main channel")
                path != "browse" -> channel.mutate(path, body)
                continuation != null -> channel.nextPage(continuation)
                "VL$refusedPlaylist" == body.getValue("browseId").jsonPrimitive.content -> null
                else -> channel.browse(body.getValue("browseId").jsonPrimitive.content)
            }
            respond(
                answer ?: "{}",
                if (answer == null) HttpStatusCode.Forbidden else HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        },
    ) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
        defaultRequest { url("https://music.youtube.com/youtubei/v1/") }
    }

    private fun Channel.mutate(path: String, body: JsonObject): String? {
        val target = body["target"]?.jsonObject
        val videoId = target?.get("videoId")?.jsonPrimitive?.content
        val playlistId = (target?.get("playlistId") ?: body["playlistId"])?.jsonPrimitive?.content
        requests += "$path ${videoId ?: playlistId.orEmpty()}".trim()
        when (path) {
            "like/like" -> if (videoId != null) likes.add(0, videoId)
            "like/removelike" ->
                if (videoId != null) likes.remove(videoId)
                else if (playlistId!!.startsWith("OLAK")) albums.remove(playlistId.removePrefix("OLAK"))
                else if (!ignoreUnlikes) playlists.remove(playlistId)
            "playlist/delete" -> if (playlists[playlistId]?.own == true) playlists.remove(playlistId) else return null
            "subscription/subscribe" -> artists += body.getValue("channelIds").jsonArray.map { it.jsonPrimitive.content }
            "browse/edit_playlist" -> {
                val list = playlists.getValue(playlistId!!).songs
                val action = body.getValue("actions").jsonArray.single().jsonObject.mapValues { it.value.jsonPrimitive.content }
                if (action["action"] == "ACTION_ADD_VIDEO") {
                    val entry = Entry(action.getValue("addedVideoId"), "added${++added}")
                    list += entry
                    return """{"status":"STATUS_SUCCEEDED","playlistEditResults":[{"playlistEditVideoAddedResultData":{"videoId":"${entry.id}","setVideoId":"${entry.setVideoId}"}}]}"""
                }
                list.removeAll { it.setVideoId == action["setVideoId"] }
                return """{"status":"STATUS_SUCCEEDED"}"""
            }
        }
        return "{}"
    }

    private fun page(contents: String) =
        """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"${if (signedOut) 0 else 1}"}]}]}$contents}"""

    private fun library(renderer: String) = page(
        ""","contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$renderer]}}}}]}}""",
    )

    private val thumbnail =
        """{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.com/i.jpg","width":60,"height":60}]}}}"""

    private fun Channel.browse(browseId: String): String {
        if (signedOut) return page("")
        return when {
            browseId == "VLLM" ->
                tracks(browseId, "Likes", own = false, likes.map { Entry(it, "like$it") }, likes.size + hiddenLikes)
            browseId == "FEmusic_liked_playlists" -> library(
                """{"gridRenderer":{"items":[${playlists.entries.joinToString(",") { (id, list) ->
                    val menu = if (list.own) ""","menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"text":{"runs":[]},"icon":{"iconType":"EDIT"},"navigationEndpoint":{}}}]}}""" else ""
                    """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"${list.title}"}]},"subtitle":{"runs":[{"text":"${list.songs.size} titres"}]},"thumbnailRenderer":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_PLAYLIST"}}}}$menu}}"""
                }}]}}""",
            )
            browseId == "FEmusic_liked_albums" -> library(
                """{"gridRenderer":{"items":[${albums.joinToString(",") {
                    """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$it"}]},"subtitle":{"runs":[{"text":"Album"}]},"thumbnailRenderer":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"MPRE$it","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}},"thumbnailOverlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"OLAK$it"}}}}}}}}"""
                }}]}}""",
            )
            browseId == "FEmusic_library_corpus_artists" -> library(
                """{"musicShelfRenderer":{"contents":[${firstPage(browseId, artists.map { id ->
                    """{"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$id"}]}}}],"thumbnail":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}}"""
                })}]}}""",
            )
            browseId.startsWith("VL") && browseId.removePrefix("VL") in playlists ->
                playlists.getValue(browseId.removePrefix("VL")).let { tracks(browseId, it.title, it.own, it.songs.toList(), it.songs.size) }
            else -> page("")
        }
    }

    private fun Channel.tracks(browseId: String, title: String, own: Boolean, songs: List<Entry>, count: Int): String {
        val header =
            """{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"$title"}]},"secondSubtitle":{"runs":[{"text":"$count titres"},{"text":" • "},{"text":"12 heures"}]}}}"""
        val base = if (own) """{"musicEditablePlaylistDetailHeaderRenderer":{"header":$header}}""" else header
        val rows = firstPage(browseId, songs.map {
            """{"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"${it.id}"}]}}}],"thumbnail":$thumbnail,"playlistItemData":{"videoId":"${it.id}","playlistSetVideoId":"${it.setVideoId}"}}}"""
        })
        return page(
            ""","contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$base]}}}}],"secondaryContents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"contents":[$rows]}}]}}}}""",
        )
    }

    private fun Channel.firstPage(list: String, rows: List<String>): String {
        rows.chunked(pageSize).drop(1).forEachIndexed { index, page -> pages["$list#${index + 1}"] = page }
        return withContinuation(list, 0, rows.take(pageSize), last = rows.size <= pageSize)
    }

    private fun withContinuation(list: String, index: Int, rows: List<String>, last: Boolean) =
        (if (last) rows else rows + """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$list#${index + 1}"}}}}""")
            .joinToString(",")

    private fun Channel.nextPage(token: String): String? {
        val list = token.substringBefore('#')
        val index = token.substringAfter('#').toInt()
        val last = "$list#${index + 1}" !in pages
        val rows = withContinuation(list, index, pages.getValue(token), last)
        val answer = { items: String -> page(""","onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[$items]}}]""") }
        return when (lostPage.takeIf { last }) {
            null -> answer(rows)
            LostPage.REFUSED -> null
            LostPage.SIGNED_OUT -> page("").replace(""""logged_in","value":"1"""", """"logged_in","value":"0"""")
            LostPage.WITHOUT_CONTENT -> page("")
            LostPage.WITHOUT_ROWS -> answer("")
        }
    }

    private fun accountMenu(name: String) =
        """{"actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"header":{"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"$name"}]},"accountPhoto":{"thumbnails":[{"url":"https://example.com/i.jpg","width":60,"height":60}]}}}}}}}]}"""

    // YouTube marks the main channel as selected, whatever the app uses.
    private fun accountsList(user: String?) = listOf(
        Triple("Main channel", "$MAIN||", user == null), Triple("Other channel", "$OTHER||$MAIN", false),
    ).joinToString(",", """{"contents":[""", "]}") { (name, dataSyncId, selected) ->
        """{"accountItem":{"accountName":{"simpleText":"$name"},"isSelected":$selected,"serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"accountSigninToken":{"signinUrl":"/signin?channel=${dataSyncId.substringBefore("||")}"}},{"datasyncIdToken":{"datasyncIdToken":"$dataSyncId"}}]}}}}"""
    }

    companion object {
        const val MAIN = "channel"
        const val OTHER = "other"
    }
}
