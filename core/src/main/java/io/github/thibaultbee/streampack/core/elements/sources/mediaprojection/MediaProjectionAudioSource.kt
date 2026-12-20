/*
 * Copyright (C) 2024 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.Manifest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSource
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.utils.HandlerThreadExecutor

/**
 * The [MediaProjectionAudioSource] class is an implementation of [IAudioSourceInternal] that
 * captures audio playback.
 *
 * @param mediaProjection The media projection
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class MediaProjectionAudioSource(
    override val mediaProjection: MediaProjection,
) : AudioRecordSource(), IMediaProjectionSource {
    private val handlerThreadExecutor =
        HandlerThreadExecutor(THREAD_NAME, Process.THREAD_PRIORITY_DEFAULT)

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            Logger.i(TAG, "Media projection stopped")

            // The projection can't be restarted: a new authorization is needed
            interrupt(SourceState.Reason.REVOKED)
        }
    }

    init {
        // Registered for the source lifetime: a revocation while idle is reported too
        mediaProjection.registerCallback(mediaProjectionCallback, handlerThreadExecutor.handler)
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun buildAudioRecord(config: AudioSourceConfig, bufferSize: Int): AudioRecord {
        val audioFormat = AudioFormat.Builder()
            .setEncoding(config.byteFormat)
            .setSampleRate(config.sampleRate)
            .setChannelMask(config.channelConfig)
            .build()

        return AudioRecord.Builder()
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            .build()
    }

    override fun release() {
        super.release()
        try {
            mediaProjection.unregisterCallback(mediaProjectionCallback)
        } catch (t: Throwable) {
            Logger.w(TAG, "Failed to unregister media projection callback: $t")
        }
        handlerThreadExecutor.quit()
    }

    companion object {
        private const val TAG = "MediaProjectionAudio"

        private const val THREAD_NAME = "MediaProjectionAudio"
    }
}
