/*
 * Copyright (C) 2026 Thibault B.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.github.thibaultbee.streampack.core.elements.sources.audio.audiorecord

import android.media.AudioRecord
import android.media.AudioTimestamp
import android.os.Build

/**
 * Generates presentation timestamps for buffers read from an [AudioRecord].
 *
 * Uses a continuous sample clock to avoid propagating hardware timestamp
 * jitter to individual audio buffers.
 *
 * Hardware timestamps are used to initialize the clock. Once initialized,
 * every subsequent buffer is timestamped using the cumulative number of
 * frames read.
 *
 * The returned timestamp corresponds to the first sample in the buffer.
 *
 * @param sampleRate the sample rate in Hz.
 * @param bytesPerFrame the number of bytes per audio frame (bytes per sample * channel count).
 */
internal class AudioRecordTimestampGenerator(
    private val sampleRate: Int,
    private val bytesPerFrame: Int
) {
    private val audioTimestamp = AudioTimestamp()

    /**
     * Timestamp of frame zero in the AudioRecord timeline.
     */
    private var clockOriginNs: Long? = null

    /**
     * Total number of frames consumed since reset().
     */
    private var totalFramesRead = 0L

    init {
        require(sampleRate > 0) {
            "sampleRate must be greater than zero"
        }
        require(bytesPerFrame > 0) {
            "bytesPerFrame must be greater than zero"
        }
    }

    /**
     * Resets the generator.
     *
     * Must be called when AudioRecord starts a new recording session.
     */
    fun reset() {
        clockOriginNs = null
        totalFramesRead = 0L
    }

    /**
     * Returns the presentation timestamp, in nanoseconds,
     * of the first sample in the buffer that has just been read.
     *
     * Must be called immediately after AudioRecord.read().
     *
     * @param audioRecord the AudioRecord instance.
     * @param sizeInBytes the number of bytes returned by AudioRecord.read().
     */
    fun generatePresentationTimeNs(
        audioRecord: AudioRecord,
        sizeInBytes: Int
    ): Long {
        require(sizeInBytes > 0) {
            "sizeInBytes must be greater than zero"
        }
        require(sizeInBytes % bytesPerFrame == 0) {
            "sizeInBytes must be a multiple of bytesPerFrame"
        }

        val framesInBuffer = sizeInBytes.toLong() / bytesPerFrame

        // Initialize the clock only once.
        if (clockOriginNs == null) {
            clockOriginNs = getClockOriginNs(
                audioRecord = audioRecord,
                framesInBuffer = framesInBuffer
            )
        }

        // Timestamp the first sample in this buffer.
        val presentationTimeNs = clockOriginNs!! +
                framesToNs(totalFramesRead)

        // Advance the clock by the actual number of frames read.
        totalFramesRead += framesInBuffer

        return presentationTimeNs
    }

    /**
     * Initializes the sample clock.
     *
     * Prefer AudioRecord's monotonic hardware timestamp.
     *
     * If unavailable, approximate the first sample's timestamp
     * using System.nanoTime() and the current buffer duration.
     */
    private fun getClockOriginNs(
        audioRecord: AudioRecord,
        framesInBuffer: Long
    ): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            audioRecord.getTimestamp(
                audioTimestamp,
                AudioTimestamp.TIMEBASE_MONOTONIC
            ) == AudioRecord.SUCCESS
        ) {
            // AudioTimestamp describes the hardware capture position.
            // Convert it into the timestamp of frame zero.
            return audioTimestamp.nanoTime -
                    framesToNs(audioTimestamp.framePosition)
        }

        // read() has already returned. Subtract the current buffer
        // duration to approximate the timestamp of its first sample.
        val framesIncludingCurrentBuffer =
            totalFramesRead + framesInBuffer

        return System.nanoTime() -
                framesToNs(framesIncludingCurrentBuffer)
    }

    /**
     * Converts a frame count into nanoseconds.
     *
     * Splitting the division avoids overflowing when multiplying
     * a large frame count by one billion.
     */
    private fun framesToNs(frames: Long): Long {
        val wholeSeconds = frames / sampleRate
        val remainingFrames = frames % sampleRate

        return wholeSeconds * NANOS_PER_SECOND +
                remainingFrames * NANOS_PER_SECOND / sampleRate
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
