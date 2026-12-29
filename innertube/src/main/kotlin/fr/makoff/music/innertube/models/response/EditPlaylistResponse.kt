package fr.makoff.music.innertube.models.response

import kotlinx.serialization.Serializable

@Serializable
data class EditPlaylistResponse(
    val status: String? = null,
    val newHeader: BrowseResponse.Header? = null,
    val playlistEditResults: List<EditResult>? = null,
) {
    @Serializable
    data class EditResult(
        val playlistEditVideoAddedResultData: AddedVideo? = null,
    )

    @Serializable
    data class AddedVideo(
        val videoId: String? = null,
        val setVideoId: String? = null,
    )

    /** YouTube reports a refused edit in the body of an HTTP 200 answer. */
    fun requireApplied(): EditPlaylistResponse = apply {
        check(status == null || status == "STATUS_SUCCEEDED") { "YouTube refused the playlist edit: $status" }
    }
}
