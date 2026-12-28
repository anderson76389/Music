package fr.makoff.music.playback.addons

import androidx.datastore.preferences.core.mutablePreferencesOf
import fr.makoff.music.playback.audio.SoundEffect
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundAddonsTest {
    @Test
    fun everyEffectIsOffByDefaultAndOppositesExcludeEachOther() {
        val preferences = mutablePreferencesOf()
        assertEquals(emptySet<SoundEffect>(), preferences.enabledSoundEffects())
        preferences.setSoundEffect(SoundEffect.BASS, true)
        preferences.setSoundEffect(SoundEffect.SPATIAL, true)
        preferences.setSoundEffect(SoundEffect.HEADPHONES, true)
        assertEquals(setOf(SoundEffect.BASS, SoundEffect.HEADPHONES), preferences.enabledSoundEffects())
        preferences.setSoundEffect(SoundEffect.BASS, false)
        assertEquals(setOf(SoundEffect.HEADPHONES), preferences.enabledSoundEffects())
    }
}
