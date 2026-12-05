package org.abs.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.abs.model.AudioDsp
import org.abs.model.DspConfig
import org.abs.model.enhancerUpsamples
import java.nio.ByteBuffer

/**
 * Runs [AudioDsp] on 16-bit PCM. It stays in the chain even when flat so that equalizer changes
 * apply at once; only the choice to double the sample rate waits for the next book.
 */
@OptIn(UnstableApi::class)
class DspProcessor(private val config: () -> DspConfig) : BaseAudioProcessor() {
    private var dsp: AudioDsp? = null
    private var active: DspConfig? = null
    private var doubled = false
    private val noise = java.util.Random()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        doubled = enhancerUpsamples(inputAudioFormat.sampleRate, config().enhancer)
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate * if (doubled) 2 else 1, inputAudioFormat.channelCount, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val wanted = config()
        if (!doubled && wanted.isBypass) {
            replaceOutputBuffer(size).put(inputBuffer).flip()
            dsp = null
            return
        }
        if (dsp == null || active != wanted) {
            // The output rate stays fixed until reconfigured; the effect itself changes at once.
            val usable = if (doubled && wanted.enhancer == org.abs.model.EnhancerLevel.OFF) wanted.copy(enhancer = org.abs.model.EnhancerLevel.LOW) else wanted
            dsp = AudioDsp(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, usable, mayUpsample = doubled)
            active = wanted
        }
        val input = FloatArray(size / 2) { inputBuffer.short / 32768f }
        val output = dsp!!.process(input)
        val buffer = replaceOutputBuffer(output.size * 2)
        // Triangular dither keeps quiet tails smooth instead of stepping when rounded back to 16 bits.
        for (s in output) buffer.putShort(Math.round(s * 32767f + noise.nextFloat() - noise.nextFloat()).coerceIn(-32768, 32767).toShort())
        buffer.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) { dsp = null }
    override fun onReset() { dsp = null; active = null }
}
