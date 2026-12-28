package fr.makoff.music.playback.addons

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import fr.makoff.music.playback.audio.SoundEffect

internal val SoundEffect.preferenceKey
    get() = booleanPreferencesKey("soundAddon_${name.lowercase()}")

internal fun Preferences.enabledSoundEffects(): Set<SoundEffect> =
    SoundEffect.entries.filterTo(mutableSetOf()) { this[it.preferenceKey] == true }

/** Spatial widens the stereo image and Headphones narrows it, so turning one on turns the other off. */
internal fun MutablePreferences.setSoundEffect(effect: SoundEffect, enabled: Boolean) {
    this[effect.preferenceKey] = enabled
    if (!enabled) return
    when (effect) {
        SoundEffect.SPATIAL -> this[SoundEffect.HEADPHONES.preferenceKey] = false
        SoundEffect.HEADPHONES -> this[SoundEffect.SPATIAL.preferenceKey] = false
        else -> Unit
    }
}
