package fr.makoff.music.innertube

import fr.makoff.music.innertube.models.response.BrowseResponse

/**
 * YouTube no longer accepts the stored session. It does not fail such a request: it answers
 * HTTP 200 with a sign-in prompt where the library should be.
 */
class SignedOutException : IllegalStateException("YouTube Music answered as if no account was signed in")

/** Without this check, a sign-in prompt reads as an account whose library is empty. */
internal fun BrowseResponse.requireSignedIn(): BrowseResponse = apply {
    val signedOut =
        responseContext.serviceTrackingParams.orEmpty().any { service ->
            service.params.any { it.key == "logged_in" && it.value == "0" }
        }
    if (signedOut) throw SignedOutException()
}
