package fr.makoff.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** Runs the sound add-ons in the player. [enabledEffects] is read on the playback thread for each buffer. */
@UnstableApi
internal class SoundEnhancerAudioProcessor(
    private val enabledEffects: () -> Set<SoundEffect>,
) : BaseAudioProcessor() {
    private var enhancer: SoundEnhancer? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        enhancer?.process(inputBuffer, output, enabledEffects()) ?: output.put(inputBuffer)
        output.flip()
    }

    // A format configured during playback only becomes active on the next flush.
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        enhancer = if (isActive) {
            SoundEnhancer(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        } else {
            null
        }
    }

    override fun onReset() {
        enhancer = null
    }
}
