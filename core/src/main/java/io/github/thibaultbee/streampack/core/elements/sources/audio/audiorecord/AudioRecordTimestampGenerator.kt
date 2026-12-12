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
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Generates the presentation timestamp of the first frame of buffers read from an [AudioRecord].
 *
 * Same as CameraX `AudioStreamImpl`.
 *
 * @param sampleRate the sample rate in Hz
 * @param bytesPerFrame the number of bytes per frame (bytes per sample * channel count)
 */
internal class AudioRecordTimestampGenerator(
    private val sampleRate: Int,
    private val bytesPerFrame: Int
) {
    private val audioTimestamp = AudioTimestamp()
    private var totalFramesRead = 0L
    private var shouldFallbackToSystemTime = false

    /**
     * Resets the generator. Must be called when the [AudioRecord] starts recording.
     */
    fun reset() {
        totalFramesRead = 0
        shouldFallbackToSystemTime = false
    }

    /**
     * Returns the presentation timestamp in nanoseconds of the buffer that has just been read.
     *
     * Must be called right after [AudioRecord.read].
     *
     * @param audioRecord the [AudioRecord]
     * @param sizeInBytes the size in bytes returned by [AudioRecord.read]
     */
    fun generatePresentationTimeNs(audioRecord: AudioRecord, sizeInBytes: Int): Long {
        val presentationTimeNs = generatePresentationTimeNs(audioRecord)
        totalFramesRead += sizeInBytes / bytesPerFrame
        return presentationTimeNs
    }

    private fun generatePresentationTimeNs(audioRecord: AudioRecord): Long {
        var presentationTimeNs = -1L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !shouldFallbackToSystemTime) {
            if (audioRecord.getTimestamp(
                    audioTimestamp,
                    AudioTimestamp.TIMEBASE_MONOTONIC
                ) == AudioRecord.SUCCESS
            ) {
                presentationTimeNs =
                    computeInterpolatedTimeNs(sampleRate, totalFramesRead, audioTimestamp)

                // Once timestamp difference is out of limit, fallback to system time.
                val timestampDiff = abs(presentationTimeNs - System.nanoTime())
                if (timestampDiff > DIFF_LIMIT_FROM_SYSTEM_TIME_NS) {
                    shouldFallbackToSystemTime = true
                    presentationTimeNs = -1
                }
            } else {
                Logger.w(TAG, "Unable to get audio timestamp")
            }
        }
        if (presentationTimeNs == -1L) {
            presentationTimeNs = System.nanoTime()
        }
        return presentationTimeNs
    }

    companion object {
        private const val TAG = "AudioRecordTimestampGenerator"

        private val DIFF_LIMIT_FROM_SYSTEM_TIME_NS = TimeUnit.MILLISECONDS.toNanos(500)

        /**
         * Computes the interpolated timestamp of [framePosition] from [timestamp].
         */
        private fun computeInterpolatedTimeNs(
            sampleRate: Int,
            framePosition: Long,
            timestamp: AudioTimestamp
        ): Long {
            val frameDiff = framePosition - timestamp.framePosition
            val compensateTimeInNanoSec = TimeUnit.SECONDS.toNanos(1) * frameDiff / sampleRate
            val resultInNanoSec = timestamp.nanoTime + compensateTimeInNanoSec
            return if (resultInNanoSec < 0) 0 else resultInNanoSec
        }
    }
}
