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
package io.github.thibaultbee.streampack.core.pipelines.outputs

import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.data.RawFrame
import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.extensions.sourceConfig
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import io.github.thibaultbee.streampack.core.utils.SurfaceUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A stub output that consumes audio and/or video from the pipeline while it streams.
 *
 * It follows the [IPipelineConnection] rules: its video surface is registered once, enabled while
 * streaming, and the connection is closed on [release].
 */
@OptIn(InternalStreamPackApi::class)
open class StubPipelineOutput(
    protected val connection: IPipelineConnection,
    private val resolution: Size = Size(640, 480)
) : IPipelineOutputInternal, IAudioFrameSink {
    override val withAudio = connection.audio != null
    override val withVideo = connection.video != null

    private val mutex = Mutex()

    final override val throwableFlow: StateFlow<Throwable?>
        field = MutableStateFlow<Throwable?>(null)

    final override val isStreamingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val audioFrameFlow: StateFlow<RawFrame?>
        field = MutableStateFlow<RawFrame?>(null)

    private val surface: Surface? = if (withVideo) SurfaceUtils.createSurface(resolution) else null
    private var isSurfaceAdded = false

    override suspend fun queueAudioFrame(frame: RawFrame) {
        audioFrameFlow.emit(frame)
    }

    /**
     * Sets the audio source configuration this output needs.
     */
    suspend fun setAudioSourceConfig(config: AudioSourceConfig) {
        requireNotNull(connection.audio).setSourceConfig(config)
    }

    /**
     * Removes the audio source configuration of this output.
     */
    suspend fun invalidateAudioSourceConfig() {
        requireNotNull(connection.audio).invalidateSourceConfig()
    }

    override suspend fun startStream() {
        Logger.i(TAG, "Start stream called")
        mutex.withLock {
            if (isStreamingFlow.value) {
                Logger.w(TAG, "Stream is already running")
                return
            }
            try {
                if (withAudio) {
                    when (val audio = requireNotNull(connection.audio) { "Pipeline has no audio" }) {
                        is ISyncAudioPipelineConsumer -> audio.start(this)
                        is IAsyncAudioPipelineConsumer -> audio.start()
                        else -> throw UnsupportedOperationException("Unknown audio consumer: $audio")
                    }
                }
                if (withVideo) {
                    val video = requireNotNull(connection.video) { "Pipeline has no video" }
                    val surface = requireNotNull(surface)
                    if (!isSurfaceAdded) {
                        video.addSurface(SurfaceDescriptor(surface, resolution))
                        isSurfaceAdded = true
                    }
                    video.start()
                    video.setSurfaceEnabled(surface, true)
                }
                isStreamingFlow.emit(true)
                Logger.i(TAG, "Stream started")
            } catch (t: Throwable) {
                stopStreamUnsafe()
                throw t
            }
        }
    }

    override suspend fun stopStream() {
        Logger.i(TAG, "Stop stream called")
        mutex.withLock {
            stopStreamUnsafe()
        }
    }

    private suspend fun stopStreamUnsafe() {
        isStreamingFlow.emit(false)
        if (withVideo) {
            surface?.let { connection.video?.setSurfaceEnabled(it, false) }
            connection.video?.stop()
        }
        if (withAudio) {
            connection.audio?.stop()
        }
        Logger.i(TAG, "Stream stopped")
    }

    override suspend fun release() {
        Logger.i(TAG, "Release called")
        mutex.withLock {
            isStreamingFlow.emit(false)
            connection.close()
        }
        surface?.release()
    }

    companion object {
        private const val TAG = "StubPipelineOutput"
    }
}

/**
 * A stub audio output with an audio configuration.
 */
@OptIn(InternalStreamPackApi::class)
class StubAudioConfigurablePipelineOutput(connection: IPipelineConnection) :
    StubPipelineOutput(connection) {
    val audioCodecConfigFlow: StateFlow<AudioCodecConfig?>
        field = MutableStateFlow<AudioCodecConfig?>(null)

    suspend fun setAudioCodecConfig(audioCodecConfig: AudioCodecConfig) {
        requireNotNull(connection.audio).setSourceConfig(audioCodecConfig.sourceConfig)
        audioCodecConfigFlow.emit(audioCodecConfig)
    }
}

/**
 * A stub video output with a video configuration.
 */
@OptIn(InternalStreamPackApi::class)
class StubVideoConfigurablePipelineOutput(connection: IPipelineConnection) :
    StubPipelineOutput(connection, resolution = Size(1280, 720)) {
    val videoCodecConfigFlow: StateFlow<VideoCodecConfig?>
        field = MutableStateFlow<VideoCodecConfig?>(null)

    suspend fun setVideoCodecConfig(videoCodecConfig: VideoCodecConfig) {
        requireNotNull(connection.video).setSourceConfig(videoCodecConfig.sourceConfig)
        videoCodecConfigFlow.emit(videoCodecConfig)
    }
}

@OptIn(InternalStreamPackApi::class)
fun StreamerPipeline.createStubOutput(
    withAudio: Boolean = true,
    withVideo: Boolean = true,
    resolution: Size = Size(640, 480)
) = createOutput(withAudio, withVideo) { connection, _, _ ->
    StubPipelineOutput(connection, resolution)
}

@OptIn(InternalStreamPackApi::class)
fun StreamerPipeline.createStubAudioConfigurableOutput() =
    createOutput(withAudio = true, withVideo = false) { connection, _, _ ->
        StubAudioConfigurablePipelineOutput(connection)
    }

@OptIn(InternalStreamPackApi::class)
fun StreamerPipeline.createStubVideoConfigurableOutput() =
    createOutput(withAudio = false, withVideo = true) { connection, _, _ ->
        StubVideoConfigurablePipelineOutput(connection)
    }
