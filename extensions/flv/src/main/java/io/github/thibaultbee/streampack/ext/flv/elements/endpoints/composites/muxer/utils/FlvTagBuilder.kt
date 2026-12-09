/*
 * Copyright (C) 2025 Thibault B.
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
package io.github.thibaultbee.streampack.ext.flv.elements.endpoints.composites.muxer.utils

import io.github.komedia.komuxer.flv.tags.FLVData
import io.github.komedia.komuxer.flv.tags.FLVTag
import io.github.komedia.komuxer.flv.tags.audio.AudioData
import io.github.komedia.komuxer.flv.tags.script.Metadata
import io.github.komedia.komuxer.flv.tags.video.VideoData
import io.github.komedia.komuxer.logger.KomuxerLogger
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.CodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.logger.Logger
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Handles FLV streams and creates FLV data from frames.
 *
 * Supports one audio and one video stream.
 *
 * Internal FLV frames handler for FLV based processing (RTMP and FLV files).
 *
 * @param audioChannel The channel that receives the audio tags.
 * @param videoChannel The channel that receives the video tags.
 */
class FlvTagBuilder(
    private val audioChannel: SendChannel<CloseableFlvTag>,
    private val videoChannel: SendChannel<CloseableFlvTag>
) {
    private val mutex = Mutex()

    private var audioStream: AudioFlvStream? = null
    private var videoStream: VideoFlvStream? = null

    val hasAudio: Boolean
        get() = audioStream != null

    val hasVideo: Boolean
        get() = videoStream != null

    /**
     * FLV metadata containing information about the audio and video streams.
     */
    val metadata: Metadata
        get() = Metadata(audioStream?.flvConfig, videoStream?.flvConfig)

    /**
     * Adds a stream to the filter.
     *
     * @param streamConfig The stream configuration.
     * @return The stream PID. 0 for audio, 1 for video.
     */
    private fun addStreamUnsafe(streamConfig: CodecConfig): Int {
        return when (streamConfig) {
            is AudioCodecConfig -> {
                if (audioStream != null) {
                    throw IllegalStateException("Audio stream already added")
                }
                audioStream = AudioFlvStream(streamConfig)
                AUDIO_STREAM_PID
            }

            is VideoCodecConfig -> {
                if (videoStream != null) {
                    throw IllegalStateException("Video stream already added")
                }
                videoStream = VideoFlvStream(streamConfig)
                VIDEO_STREAM_PID
            }
        }
    }

    /**
     * Adds multiple streams to the filter.
     *
     * @param streamConfigs The list of stream configurations.
     * @return A map of stream configurations to their corresponding stream PIDs.
     */
    suspend fun addStreams(streamConfigs: List<CodecConfig>) = mutex.withLock {
        streamConfigs.associateWith { addStreamUnsafe(it) }
    }

    /**
     * Adds a stream to the filter.
     *
     * @param streamConfig The stream configuration.
     * @return The stream PID. 0 for audio, 1 for video.
     */
    suspend fun addStream(streamConfig: CodecConfig) = mutex.withLock {
        addStreamUnsafe(streamConfig)
    }

    suspend fun clearStreams() {
        mutex.withLock {
            audioStream = null
            videoStream = null
        }
    }

    /**
     * To call for every tag that is lost (dropped or not written). If [data] is a sequence header,
     * its stream sends it again with its next frame (next key frame for video): without it, the
     * next frames can't be decoded.
     */
    fun onTagLost(data: FLVData) {
        if (!data.isSequenceHeader) {
            return
        }
        when (data) {
            is AudioData -> audioStream?.resendSequenceStart()
            is VideoData -> videoStream?.resendSequenceStart()
            else -> Unit
        }
    }

    suspend fun write(
        frame: Frame,
        ts: Int,
        streamPid: Int
    ) {
        if (ts < 0) {
            Logger.w(
                TAG,
                "Negative timestamp $ts for frame $frame. Frame will be dropped."
            )
            frame.close()
            return
        }

        val stream: FlvStream
        val channel: SendChannel<CloseableFlvTag>
        when (streamPid) {
            AUDIO_STREAM_PID -> {
                stream = audioStream ?: throw IllegalStateException("Audio stream not added")
                channel = audioChannel
            }

            VIDEO_STREAM_PID -> {
                stream = videoStream ?: throw IllegalStateException("Video stream not added")
                channel = videoChannel
            }

            else -> throw IllegalArgumentException("Invalid stream PID $streamPid for frame $frame")
        }
        val flvDatas = stream.create(frame)
        if (flvDatas.isEmpty()) {
            frame.close()
            return
        }
        flvDatas.forEachIndexed { index, flvData ->
            if (index == flvDatas.lastIndex) {
                // Pass the close callback on the last element
                channel.send(CloseableFlvTag(FLVTag(ts, flvData)) { frame.close() })
            } else {
                channel.send(CloseableFlvTag(FLVTag(ts, flvData)))
            }
        }
    }

    companion object {
        private const val TAG = "FlvTagBuilder"

        private const val AUDIO_STREAM_PID = 0
        private const val VIDEO_STREAM_PID = 1

        init {
            KomuxerLogger.logger = KomuxerLoggerImpl()
        }
    }
}
