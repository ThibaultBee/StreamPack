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
import io.github.thibaultbee.streampack.core.logger.Logger

/**
 * Generates presentation timestamps for buffers read from an [AudioRecord].
 *
 * Uses a continuous sample clock to avoid propagating hardware timestamp jitter to individual
 * audio buffers: every buffer is timestamped with `clock origin + frames read / sample rate`.
 *
 * An origin is the timestamp of frame zero (the first frame of the recording):
 * - hardware origin: estimated from a hardware timestamp ([AudioRecord.getTimestamp]):
 *   `nanoTime - framePosition / sampleRate`.
 * - system origin: estimated from [System.nanoTime], when there is no hardware timestamp.
 * - clock origin: the origin used to timestamp buffers. It is initially estimated from the system
 *   clock, then initialized or corrected forward using stable hardware timestamps.
 *
 * On a device with reliable hardware timestamps, all hardware origins are the same: their spread
 * over the last second is the jitter. Only when the jitter is low is the clock origin moved to the
 * hardware origin, and only forward, when the hardware origin is ahead by more than
 * [MIN_CLOCK_CORRECTION_NS]. The clock origin never moves backward, so the timestamps never go
 * backward.
 *
 * A low jitter means that the hardware timestamps are stable, not that no frames were dropped:
 * dropped frames only move the hardware origin forward if the hardware frame position does not
 * count them.
 *
 * The returned timestamp corresponds to the first sample in the buffer.
 *
 * @param sampleRate the sample rate in Hz.
 * @param bytesPerFrame the number of bytes per audio frame (bytes per sample * channel count).
 * @param systemNanoTime the monotonic system clock, in the hardware timestamp timebase.
 */
internal class AudioRecordTimestampGenerator(
    private val sampleRate: Int,
    private val bytesPerFrame: Int,
    private val systemNanoTime: () -> Long = System::nanoTime
) {
    private val audioTimestamp = AudioTimestamp()
    private val jitterWindow = JitterWindow()

    /**
     * The origin used to timestamp the buffers.
     */
    private var clockOriginNs: Long? = null

    /**
     * Total number of frames consumed since [reset].
     */
    private var totalFramesRead = 0L

    /**
     * Last used hardware timestamp. Only newer ones are used.
     */
    private var lastFramePosition = Long.MIN_VALUE
    private var lastNanoTime = Long.MIN_VALUE

    init {
        require(sampleRate > 0) { "sampleRate must be greater than zero" }
        require(bytesPerFrame > 0) { "bytesPerFrame must be greater than zero" }
    }

    /**
     * Resets the generator.
     *
     * Must be called when AudioRecord starts a new recording session.
     */
    fun reset() {
        clockOriginNs = null
        totalFramesRead = 0L
        lastFramePosition = Long.MIN_VALUE
        lastNanoTime = Long.MIN_VALUE
        jitterWindow.clear()
    }

    /**
     * Returns the presentation timestamp, in nanoseconds, of the first sample in the buffer that
     * has just been read.
     *
     * Must be called immediately after AudioRecord.read().
     *
     * @param audioRecord the AudioRecord instance.
     * @param sizeInBytes the number of bytes returned by AudioRecord.read().
     */
    fun generatePresentationTimeNs(audioRecord: AudioRecord, sizeInBytes: Int): Long {
        require(sizeInBytes > 0) { "sizeInBytes must be greater than zero" }
        require(sizeInBytes % bytesPerFrame == 0) {
            "sizeInBytes must be a multiple of bytesPerFrame"
        }

        val framesInBuffer = sizeInBytes.toLong() / bytesPerFrame

        val hardwareOriginNs =
            readNewHardwareTimestamp(audioRecord)?.let { (framePosition, nanoTime) ->
                // Converts the hardware capture position into the timestamp of frame zero.
                (nanoTime - framesToNs(framePosition)).also { jitterWindow.add(nanoTime, it) }
            }

        // Timestamp the first sample in this buffer, then advance the clock.
        val presentationTimeNs =
            updateClockOrigin(hardwareOriginNs, framesInBuffer) + framesToNs(totalFramesRead)

        totalFramesRead += framesInBuffer
        return presentationTimeNs
    }

    /**
     * Initializes the clock origin (from [hardwareOriginNs], or the system origin) or moves it
     * forward to [hardwareOriginNs] when needed.
     *
     * @return the updated clock origin
     */
    private fun updateClockOrigin(hardwareOriginNs: Long?, framesInBuffer: Long): Long {
        val currentClockOriginNs = clockOriginNs

        val newClockOriginNs = when {
            // No clock yet: use hardware only after its stability is established.
            currentClockOriginNs == null -> {
                if (hardwareOriginNs != null && jitterWindow.isJitterLow) {
                    hardwareOriginNs
                } else {
                    getSystemOriginNs(framesInBuffer)
                }
            }

            // Once initialized, only apply stable, forward hardware corrections.
            hardwareOriginNs != null &&
                    jitterWindow.isJitterLow &&
                    hardwareOriginNs - currentClockOriginNs > MIN_CLOCK_CORRECTION_NS -> {
                Logger.w(
                    TAG,
                    "Audio clock origin moved forward by " +
                            "${(hardwareOriginNs - currentClockOriginNs) / 1_000} us"
                )
                hardwareOriginNs
            }

            else -> currentClockOriginNs
        }

        clockOriginNs = newClockOriginNs
        return newClockOriginNs
    }

    /**
     * Returns the AudioRecord monotonic hardware timestamp as (frame position, time), or null if
     * it is not available, invalid (negative position) or not newer than the last one: both the
     * position and the time must move forward.
     */
    private fun readNewHardwareTimestamp(audioRecord: AudioRecord): Pair<Long, Long>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return null
        }

        if (audioRecord.getTimestamp(
                audioTimestamp,
                AudioTimestamp.TIMEBASE_MONOTONIC
            ) != AudioRecord.SUCCESS
        ) {
            return null
        }

        val framePosition = audioTimestamp.framePosition
        val nanoTime = audioTimestamp.nanoTime

        if (framePosition < 0L ||
            framePosition <= lastFramePosition ||
            nanoTime <= lastNanoTime
        ) {
            return null
        }

        lastFramePosition = framePosition
        lastNanoTime = nanoTime
        return framePosition to nanoTime
    }

    /**
     * Returns the system origin: the timestamp of frame zero approximated with the system clock,
     * when there is no hardware timestamp.
     *
     * This is an approximation: it assumes that the last sample of the buffer was captured when
     * read() returned. It is late when AudioRecord had buffered audio waiting to be read, or when
     * the calling thread was delayed. Since the clock origin only moves forward, this lateness is
     * not corrected.
     */
    private fun getSystemOriginNs(framesInBuffer: Long) =
        systemNanoTime() - framesToNs(totalFramesRead + framesInBuffer)

    /**
     * Converts a frame count into nanoseconds.
     *
     * Splitting the division avoids overflowing when multiplying a large frame count by one
     * billion.
     */
    private fun framesToNs(frames: Long): Long {
        val wholeSeconds = frames / sampleRate
        val remainingFrames = frames % sampleRate
        return wholeSeconds * NANOS_PER_SECOND + remainingFrames * NANOS_PER_SECOND / sampleRate
    }

    /**
     * The hardware origins of the last [JITTER_WINDOW_NS] (at most [MAX_HARDWARE_ORIGINS]) and
     * their spread.
     *
     * A low spread indicates stable hardware timestamp measurements.
     * It does not guarantee that no audio frames have been dropped.
     */
    private class JitterWindow {
        private val timesNs = ArrayDeque<Long>()
        private val hardwareOriginsNs = ArrayDeque<Long>()

        /**
         * Whether there are enough hardware origins and their spread is at most
         * [MAX_HARDWARE_ORIGIN_SPREAD_NS].
         */
        var isJitterLow = false
            private set

        fun add(nanoTime: Long, hardwareOriginNs: Long) {
            timesNs.addLast(nanoTime)
            hardwareOriginsNs.addLast(hardwareOriginNs)

            while (nanoTime - timesNs.first() > JITTER_WINDOW_NS ||
                hardwareOriginsNs.size > MAX_HARDWARE_ORIGINS
            ) {
                timesNs.removeFirst()
                hardwareOriginsNs.removeFirst()
            }

            val isJitterLow = hasLowJitter()
            if (isJitterLow != this.isJitterLow) {
                Logger.i(TAG, "Audio timestamp jitter is ${if (isJitterLow) "low" else "high"}")
                this.isJitterLow = isJitterLow
            }
        }

        private fun hasLowJitter(): Boolean {
            if (hardwareOriginsNs.size < MIN_HARDWARE_ORIGINS) {
                return false
            }

            // Ensure observations are spread over time, not clustered together.
            if (timesNs.last() - timesNs.first() < MIN_JITTER_SAMPLE_SPAN_NS) {
                return false
            }

            val min = hardwareOriginsNs.minOrNull() ?: return false
            val max = hardwareOriginsNs.maxOrNull() ?: return false

            return max - min <= MAX_HARDWARE_ORIGIN_SPREAD_NS
        }

        fun clear() {
            timesNs.clear()
            hardwareOriginsNs.clear()
            isJitterLow = false
        }
    }

    private companion object {
        const val TAG = "AudioRecordTimestampGenerator"

        const val NANOS_PER_SECOND = 1_000_000_000L

        /**
         * Maximum spread of hardware origins considered stable.
         */
        const val MAX_HARDWARE_ORIGIN_SPREAD_NS = 5_000_000L

        /**
         * Minimum forward clock-origin difference required to apply a correction.
         */
        const val MIN_CLOCK_CORRECTION_NS = 5_000_000L

        /**
         * Duration of the hardware origins used to measure the jitter.
         */
        const val JITTER_WINDOW_NS = NANOS_PER_SECOND

        /**
         * Minimum time span covered by hardware timestamp observations before
         * considering the hardware clock stable.
         */
        const val MIN_JITTER_SAMPLE_SPAN_NS = 200_000_000L

        /**
         * Minimum number of hardware origins to measure the jitter.
         */
        const val MIN_HARDWARE_ORIGINS = 5

        /**
         * Maximum number of hardware origins kept, in case of a high polling rate.
         */
        const val MAX_HARDWARE_ORIGINS = 128
    }
}
