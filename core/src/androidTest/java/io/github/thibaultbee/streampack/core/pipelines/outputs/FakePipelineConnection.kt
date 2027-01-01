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

import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

/**
 * An [IPipelineConnection] for testing an output without a pipeline.
 *
 * It records the calls in [events], in order.
 */
@OptIn(InternalStreamPackApi::class)
class FakePipelineConnection(withAudio: Boolean = true, withVideo: Boolean = true) :
    IPipelineConnection {
    private val _events = mutableListOf<String>()

    /**
     * The calls received, in order.
     */
    val events: List<String>
        get() = synchronized(_events) { _events.toList() }

    private fun record(event: String) {
        synchronized(_events) { _events += event }
    }

    var isClosed = false
        private set

    override val audio: FakeAudioConsumer? = if (withAudio) FakeAudioConsumer() else null
    override val video: FakeVideoConsumer? = if (withVideo) FakeVideoConsumer() else null

    override suspend fun close() {
        record("close")
        isClosed = true
        video?.surface?.let { video.removeSurface(it.surface) }
        audio?.stop()
        video?.stop()
    }

    /**
     * A push mode audio consumer.
     */
    inner class FakeAudioConsumer : ISyncAudioPipelineConsumer {
        /**
         * Called before a source configuration is accepted. Throw to reject it.
         */
        var onSetSourceConfig: suspend (AudioSourceConfig) -> Unit = {}

        /**
         * Called before a start is accepted. Throw to reject it.
         */
        var onStart: suspend () -> Unit = {}

        var sourceConfig: AudioSourceConfig? = null
            private set

        var sink: IAudioFrameSink? = null
            private set

        val isStarted: Boolean
            get() = sink != null

        override suspend fun setSourceConfig(config: AudioSourceConfig) {
            onSetSourceConfig(config)
            sourceConfig = config
            record("audio.setSourceConfig")
        }

        override suspend fun invalidateSourceConfig() {
            sourceConfig = null
            record("audio.invalidateSourceConfig")
        }

        override suspend fun start(sink: IAudioFrameSink) {
            onStart()
            this.sink = sink
            record("audio.start")
        }

        override suspend fun stop() {
            sink = null
            record("audio.stop")
        }
    }

    inner class FakeVideoConsumer : IVideoPipelineConsumer {
        /**
         * Called before a source configuration is accepted. Throw to reject it.
         */
        var onSetSourceConfig: suspend (VideoSourceConfig) -> Unit = {}

        /**
         * Called before a start is accepted. Throw to reject it.
         */
        var onStart: suspend () -> Unit = {}

        /**
         * Called before a surface is enabled or disabled.
         */
        var onSetSurfaceEnabled: suspend (Boolean) -> Unit = {}

        var sourceConfig: VideoSourceConfig? = null
            private set

        var surface: SurfaceDescriptor? = null
            private set

        var isSurfaceEnabled = false
            private set

        var isStarted = false
            private set

        override suspend fun setSourceConfig(config: VideoSourceConfig) {
            onSetSourceConfig(config)
            sourceConfig = config
            record("video.setSourceConfig")
        }

        override suspend fun invalidateSourceConfig() {
            sourceConfig = null
            record("video.invalidateSourceConfig")
        }

        override suspend fun addSurface(descriptor: SurfaceDescriptor) {
            val registered = surface
            require((registered == null) || (registered.surface == descriptor.surface)) {
                "Another surface is registered"
            }
            surface = descriptor
            isSurfaceEnabled = false
            record("video.addSurface")
        }

        override suspend fun removeSurface(surface: Surface) {
            if (this.surface?.surface == surface) {
                this.surface = null
                isSurfaceEnabled = false
                record("video.removeSurface")
            }
        }

        override suspend fun setSurfaceEnabled(surface: Surface, isEnabled: Boolean) {
            onSetSurfaceEnabled(isEnabled)
            if (this.surface?.surface == surface) {
                isSurfaceEnabled = isEnabled
                record("video.setSurfaceEnabled($isEnabled)")
            } else if (isEnabled) {
                throw IllegalStateException("Surface is not registered")
            }
        }

        override suspend fun start() {
            onStart()
            isStarted = true
            record("video.start")
        }

        override suspend fun stop() {
            isStarted = false
            record("video.stop")
        }
    }
}
