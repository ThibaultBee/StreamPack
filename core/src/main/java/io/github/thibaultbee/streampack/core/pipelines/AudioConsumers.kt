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
package io.github.thibaultbee.streampack.core.pipelines

import android.content.Context
import io.github.thibaultbee.streampack.core.elements.data.RawFrame
import io.github.thibaultbee.streampack.core.elements.data.copy
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.extensions.isCompatibleWith
import io.github.thibaultbee.streampack.core.elements.utils.extensions.update
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.inputs.AudioInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.IAsyncAudioPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.outputs.IAudioFrameSink
import io.github.thibaultbee.streampack.core.pipelines.outputs.IAudioPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.outputs.ISyncAudioPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.utils.SourceConfigUtils
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The audio input and its consumers: the audio consumers of the outputs.
 *
 * In [AudioInputMode.PUSH], it delivers each frame to the sinks of the started consumers. In
 * [AudioInputMode.CALLBACK], a single output consumes audio and pulls the frames.
 *
 * @param onInputRunningChanged see [InputConsumers]
 */
@OptIn(InternalStreamPackApi::class)
internal class AudioConsumers(
    context: Context,
    private val mode: AudioInputMode,
    dispatcherProvider: IDispatcherProvider,
    onInputRunningChanged: (isRunning: Boolean) -> Unit
) {
    val input = AudioInput(
        context,
        when (mode) {
            AudioInputMode.PUSH -> AudioInput.Config.Push(::queueAudioFrame)
            AudioInputMode.CALLBACK -> AudioInput.Config.Callback
        },
        dispatcherProvider
    )

    private val consumers = InputConsumers(
        object : InputConsumers.Input<AudioSourceConfig> {
            override val name = "audio"
            override val hasSource get() = input.sourceFlow.value != null
            override val sourceConfig get() = input.sourceConfigFlow.value
            override fun merge(configs: Collection<AudioSourceConfig>) =
                SourceConfigUtils.buildAudioSourceConfig(configs.toSet())

            override fun isCompatible(config: AudioSourceConfig, inputConfig: AudioSourceConfig) =
                config.isCompatibleWith(inputConfig)

            override suspend fun setSourceConfig(config: AudioSourceConfig) =
                input.setSourceConfig(config)

            override suspend fun start() = input.startStream()
            override suspend fun stop() = input.stopStream()
        },
        dispatcherProvider.default,
        onInputRunningChanged
    )

    /**
     * Held while a frame is delivered. [SyncAudioConsumer.stop] takes it to wait for a delivery in
     * progress.
     */
    private val deliveryMutex = Mutex()

    /**
     * The sinks of the started push consumers, in start order. Published for [queueAudioFrame].
     */
    private val sinks = AtomicReference<Map<SyncAudioConsumer, IAudioFrameSink>>(emptyMap())

    /**
     * Creates the audio consumer of an output.
     *
     * @throws Throwable in [AudioInputMode.CALLBACK], if another output already consumes audio
     */
    fun createConsumer(): AudioConsumer {
        val consumer = when (mode) {
            AudioInputMode.PUSH -> SyncAudioConsumer()
            AudioInputMode.CALLBACK -> AsyncAudioConsumer()
        }
        consumers.register(consumer) { registered ->
            if (mode == AudioInputMode.CALLBACK) {
                require(registered.isEmpty()) {
                    "Only one output can consume audio in callback mode"
                }
            }
        }
        return consumer
    }

    /**
     * Delivers a frame to every started sink, in push mode. Each sink gets its own copy.
     */
    private suspend fun queueAudioFrame(frame: RawFrame) = deliveryMutex.withLock {
        val sinks = sinks.get().values.toList()
        if (sinks.isEmpty()) {
            Logger.w(TAG, "No audio sink to process the frame")
            frame.close()
            return@withLock
        }
        sinks.forEachIndexed { index, sink ->
            try {
                sink.queueAudioFrame(
                    if (index == sinks.lastIndex) {
                        frame
                    } else {
                        frame.copy(rawBuffer = frame.rawBuffer.duplicate())
                    }
                )
            } catch (t: Throwable) {
                Logger.e(TAG, "Error while queueing audio frame to $sink: $t")
            }
        }
    }

    abstract inner class AudioConsumer : IAudioPipelineConsumer {
        override suspend fun setSourceConfig(config: AudioSourceConfig) =
            consumers.setSourceConfig(this, config)

        override suspend fun invalidateSourceConfig() = consumers.invalidateSourceConfig(this)

        override suspend fun stop() = consumers.stop(this)

        /**
         * Stops consuming and forgets this consumer: its connection is closed.
         */
        suspend fun close() {
            stop()
            consumers.unregister(this)
        }
    }

    /**
     * The audio consumer in [AudioInputMode.PUSH]: the frames are pushed to its sink.
     */
    private inner class SyncAudioConsumer : AudioConsumer(), ISyncAudioPipelineConsumer {
        override suspend fun start(sink: IAudioFrameSink) {
            consumers.start(this)
            sinks.update { it + (this to sink) }
        }

        override suspend fun stop() {
            sinks.update { it - this }
            consumers.stop(this)
            // Waits for a delivery in progress: no frame reaches the sink after this.
            deliveryMutex.withLock { }
        }
    }

    /**
     * The audio consumer in [AudioInputMode.CALLBACK]: the output pulls the frames.
     */
    private inner class AsyncAudioConsumer : AudioConsumer(), IAsyncAudioPipelineConsumer {
        override val frameRequestedListener
            get() = input.frameRequestedListener

        override suspend fun start() = consumers.start(this)
    }

    private companion object {
        private const val TAG = "AudioConsumers"
    }
}
