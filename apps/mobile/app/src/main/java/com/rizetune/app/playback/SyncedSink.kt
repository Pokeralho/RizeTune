package com.rizetune.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Tells [Spectrum] the media time of every buffer it is about to analyse and how far playback has actually got
 * (the sink's audible position, which already accounts for the AudioTrack's buffering latency).
 */
@OptIn(UnstableApi::class)
class SyncedSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        Spectrum.pendingPtsUs = presentationTimeUs
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val p = super.getCurrentPositionUs(sourceEnded)
        if (p != AudioSink.CURRENT_POSITION_NOT_SET) { Spectrum.audibleUs = p; Spectrum.audibleAtNs = System.nanoTime() }
        return p
    }

    override fun flush() { Spectrum.audibleAtNs = 0L; super.flush() }
}
