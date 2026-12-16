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
package io.github.thibaultbee.streampack.core.pipelines

import android.content.Context
import io.github.thibaultbee.streampack.core.elements.processing.video.DefaultSurfaceProcessorFactory
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor
import io.github.thibaultbee.streampack.core.interfaces.IStreamer
import io.github.thibaultbee.streampack.core.interfaces.IWithAudioSource
import io.github.thibaultbee.streampack.core.interfaces.IWithVideoSource
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.IPipelineConnection
import io.github.thibaultbee.streampack.core.pipelines.outputs.IPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.IPipelineOutputInternal
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.IEncodingPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.isStreaming
import io.github.thibaultbee.streampack.core.pipelines.utils.MultiThrowable
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The main pipeline for the streamer.
 *
 * Outputs are created by the pipeline with [createOutput] (see also the `createEncodingOutput`
 * extension). Each output
 * receives an [IPipelineConnection] that it uses to consume audio and video. An input runs while
 * at least one output consumes it.
 *
 * Locking rule: the pipeline never holds a lock while it calls an output.
 *
 * @param context the application context
 * @param withAudio whether the streamer has audio. It will create necessary audio components.
 * @param withVideo whether the streamer has video. It will create necessary video components.
 * @param audioInputMode the audio output mode. It can be [AudioInputMode.PUSH] or [AudioInputMode.CALLBACK]. Only use [AudioInputMode.CALLBACK] when you have a single audio output that pulls audio frames (such as an encoding output). By default, it is [AudioInputMode.PUSH].
 * @param surfaceProcessorFactory the factory to create the surface processor
 * @param dispatcherProvider the coroutine dispatcher
 */
@InternalStreamPackApi
open class StreamerPipeline(
    protected val context: Context,
    val withAudio: Boolean = true,
    val withVideo: Boolean = true,
    private val audioInputMode: AudioInputMode = AudioInputMode.PUSH,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    protected val dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) : IWithVideoSource, IWithAudioSource, IStreamer {
    private val coroutineScope = CoroutineScope(dispatcherProvider.default)
    private val isReleaseRequested = AtomicBoolean(false)

    private val _throwableFlow = MutableStateFlow<Throwable?>(null)
    override val throwableFlow = _throwableFlow.asStateFlow()

    // INPUTS
    private val audioConsumers = if (withAudio) {
        AudioConsumers(context, audioInputMode, dispatcherProvider, ::onInputRunningChanged)
    } else {
        null
    }
    override val audioInput: IAudioInput
        get() = requireNotNull(audioConsumers?.input) { "Audio input is not available" }

    private val videoConsumers = if (withVideo) {
        VideoConsumers(
            context,
            surfaceProcessorFactory,
            dispatcherProvider,
            ::isMirroringRequired,
            ::onInputRunningChanged
        )
    } else {
        null
    }
    override val videoInput: IVideoInput
        get() = requireNotNull(videoConsumers?.input) { "Video input is not available" }

    private val _isStreamingFlow = MutableStateFlow(false)

    /**
     * State flow of the streaming state.
     *
     * It is true if a least one input (audio or video) is streaming.
     */
    override val isStreamingFlow: StateFlow<Boolean> = _isStreamingFlow.asStateFlow()

    /**
     * Called by the consumers when one of them has started an input, or when the last one has
     * stopped it.
     */
    private fun onInputRunningChanged(isRunning: Boolean) {
        val isAudioInputStreaming = audioConsumers?.input?.isStreamingFlow?.value == true
        val isVideoInputStreaming = videoConsumers?.input?.isStreamingFlow?.value == true
        _isStreamingFlow.value = isRunning || isAudioInputStreaming || isVideoInputStreaming
    }

    // OUTPUTS
    /**
     * The connections of the outputs that are not closed. Guarded by itself.
     */
    private val connections = mutableListOf<PipelineConnection>()

    private val outputs: List<IPipelineOutputInternal>
        get() = synchronized(connections) { connections.map { it.output } }

    init {
        require(withAudio || withVideo) { "At least one of audio or video must be set" }

        videoConsumers?.input?.let { input ->
            coroutineScope.launch {
                /**
                 * Skip the value replayed on subscription: only react to a change of state.
                 * This collector may subscribe after outputs have started streaming but before
                 * the inputs have started; reacting to the initial `false` would stop all
                 * outputs.
                 */
                input.isStreamingFlow.drop(1).collect { isStreaming ->
                    if (isReleaseRequested.get()) {
                        Logger.w(TAG, "Pipeline is released, dropping video streaming state")
                        return@collect
                    }

                    if (!isStreaming) {
                        if (audioConsumers?.input?.isStreamingFlow?.value == true) {
                            Logger.i(TAG, "Video input is stopped: stopping video only outputs")
                            stopStreamOutputs(outputs.filter { !it.withAudio && it.isStreaming })
                        } else {
                            Logger.i(TAG, "Video input is stopped: stopping all outputs")
                            _isStreamingFlow.emit(false)
                            stopStreamOutputs(outputs.filter { it.isStreaming })
                        }
                    }
                }
            }
        }

        audioConsumers?.input?.let { input ->
            coroutineScope.launch {
                /**
                 * Skip the value replayed on subscription: only react to a change of state.
                 * This collector may subscribe after outputs have started streaming but before
                 * the inputs have started; reacting to the initial `false` would stop all
                 * outputs.
                 */
                input.isStreamingFlow.drop(1).collect { isStreaming ->
                    if (isReleaseRequested.get()) {
                        Logger.w(TAG, "Pipeline is released, dropping audio streaming state")
                        return@collect
                    }

                    if (!isStreaming) {
                        if (videoConsumers?.input?.isStreamingFlow?.value == true) {
                            Logger.i(TAG, "Audio input is stopped: stopping audio only outputs")
                            stopStreamOutputs(outputs.filter { !it.withVideo && it.isStreaming })
                        } else {
                            Logger.i(TAG, "Audio input is stopped: stopping all outputs")
                            _isStreamingFlow.emit(false)
                            stopStreamOutputs(outputs.filter { it.isStreaming })
                        }
                    }
                }
            }
        }
    }

    /**
     * Whether the output surface needs to be mirrored.
     */
    protected open fun isMirroringRequired(): Boolean {
        return false
    }

    // OUTPUTS
    /**
     * Creates an output connected to the pipeline.
     *
     * The connection only has the consumers of the media the output consumes:
     * [IPipelineConnection.audio] if [withAudio] and the pipeline has audio,
     * [IPipelineConnection.video] if [withVideo] and the pipeline has video.
     *
     * The output is registered once [factory] returns. Releasing the output removes it from the
     * pipeline.
     *
     * @param withAudio whether the output consumes audio. Ignored if the pipeline has no audio.
     * @param withVideo whether the output consumes video. Ignored if the pipeline has no video.
     * @param factory the factory that creates the output with its connection
     * @return the output created
     * @throws Throwable in [AudioInputMode.CALLBACK], if the output consumes audio and another
     * output already does
     */
    fun <T : IPipelineOutputInternal> createOutput(
        withAudio: Boolean = this.withAudio,
        withVideo: Boolean = this.withVideo,
        factory: IPipelineOutputInternal.Factory<T>
    ): T {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Pipeline is released")
        }
        require(withAudio || withVideo) { "At least one of audio or video must be set" }
        val connectionWithAudio = this.withAudio && withAudio
        val connectionWithVideo = this.withVideo && withVideo
        require(connectionWithAudio || connectionWithVideo) {
            "The output needs audio or video that the pipeline does not have"
        }
        val connection = PipelineConnection(connectionWithAudio, connectionWithVideo)
        val output = factory.create(connection, context, dispatcherProvider)
        connection.output = output
        synchronized(connections) {
            if (isReleaseRequested.get()) {
                throw IllegalStateException("Pipeline is released")
            }
            connections += connection
        }
        return output
    }

    /**
     * Try to start all streams.
     *
     * If an [IEncodingPipelineOutput] is not opened, it won't start the stream and will throw an
     * exception. But the other outputs will be started.
     */
    override suspend fun startStream() {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Pipeline is released")
        }

        withContext(dispatcherProvider.default) {
            val outputs = outputs
            require(outputs.isNotEmpty()) { "At least one output must be created" }

            val exceptions = mutableListOf<Throwable>()
            outputs.map { output ->
                coroutineScope.launch {
                    try {
                        output.startStream()
                    } catch (t: Throwable) {
                        synchronized(exceptions) {
                            exceptions += t
                        }
                        Logger.w(
                            TAG,
                            "startStream: Can't start output $output: ${t.message}"
                        )
                    }
                }
            }.joinAll()

            if (exceptions.isNotEmpty()) {
                if (exceptions.size == 1) {
                    throw exceptions.first()
                } else {
                    throw MultiThrowable(exceptions)
                }
            }
        }
    }

    /**
     * Stops all inputs streams.
     */
    private suspend fun stopStreamInputsUnsafe() {
        try {
            try {
                audioConsumers?.input?.stopStream()
            } catch (t: Throwable) {
                Logger.w(TAG, "stopStream: Can't stop audio input: ${t.message}")
            }
            try {
                videoConsumers?.input?.stopStream()
            } catch (t: Throwable) {
                Logger.w(TAG, "stopStream: Can't stop video input: ${t.message}")
            }
        } finally {
            _isStreamingFlow.emit(false)
        }
    }

    private suspend fun stopStreamOutputs(outputs: List<IPipelineOutput>) {
        outputs.map { output ->
            coroutineScope.launch {
                try {
                    output.stopStream()
                } catch (t: Throwable) {
                    Logger.w(TAG, "stopStream: Can't stop output $output: ${t.message}")
                }
            }
        }.joinAll()
    }

    /**
     * Stops all streams.
     *
     * It calls [IPipelineOutput.stopStream] on all outputs, then stops the audio and video
     * sources. Stopping the outputs first lets each of them stop consuming in order (for an
     * encoding output: stop drawing into the encoder surface before the encoder is flushed).
     */
    override suspend fun stopStream() {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Pipeline is released")
        }
        withContext(dispatcherProvider.default) {
            stopStreamOutputs(outputs)

            stopStreamInputsUnsafe()
        }
    }

    private suspend fun releaseSourcesUnsafe() {
        try {
            audioConsumers?.input?.release()
        } catch (t: Throwable) {
            Logger.w(TAG, "release: Can't release audio input: ${t.message}")
        }
        try {
            videoConsumers?.input?.release()
        } catch (t: Throwable) {
            Logger.w(TAG, "release: Can't release video input: ${t.message}")
        }
    }

    /**
     * Releases all resources.
     *
     * It calls [IPipelineOutput.release] on all outputs, then releases the audio and video sources
     * and the processors.
     */
    override suspend fun release() {
        if (isReleaseRequested.getAndSet(true)) {
            Logger.w(TAG, "Already released")
            return
        }
        Logger.d(TAG, "Releasing pipeline")
        withContext(dispatcherProvider.default) {
            // Outputs: each output disconnects itself while the inputs are still alive.
            outputs.forEach { output ->
                try {
                    output.release()
                } catch (t: Throwable) {
                    Logger.w(TAG, "release: Can't release output $output: ${t.message}")
                }
            }
            // Outputs that did not close their connection
            synchronized(connections) { connections.toList() }.forEach {
                try {
                    it.close()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't close the connection of ${it.output}: ${t.message}"
                    )
                }
            }
            Logger.d(TAG, "Outputs released")

            // Sources
            try {
                releaseSourcesUnsafe()
            } catch (t: Throwable) {
                Logger.w(TAG, "release: Can't release sources: ${t.message}")
            }
            Logger.d(TAG, "Sources released")

            coroutineScope.cancel()
        }
    }

    /**
     * The connection of an output to this pipeline: its audio consumer and its video consumer.
     *
     * @param withAudio whether the output consumes audio: the connection has an audio consumer
     * @param withVideo whether the output consumes video: the connection has a video consumer
     */
    private inner class PipelineConnection(withAudio: Boolean, withVideo: Boolean) :
        IPipelineConnection {
        lateinit var output: IPipelineOutputInternal
        private val isClosed = AtomicBoolean(false)

        override val audio = if (withAudio) audioConsumers?.createConsumer() else null
        override val video = if (withVideo) videoConsumers?.createConsumer() else null

        override suspend fun close() {
            if (isClosed.getAndSet(true)) {
                return
            }
            // The surface first: the pipeline stops drawing into it before anything else
            try {
                video?.close()
            } catch (t: Throwable) {
                Logger.w(TAG, "close: Can't close the video consumer of $output: ${t.message}")
            }
            try {
                audio?.close()
            } catch (t: Throwable) {
                Logger.w(TAG, "close: Can't close the audio consumer of $output: ${t.message}")
            }
            synchronized(connections) { connections.remove(this) }
        }

        override fun toString() = "PipelineConnection(output=$output)"
    }

    companion object {
        private const val TAG = "StreamerPipeline"
    }
}

/**
 * Clean and reset the pipeline synchronously.
 *
 * @see [StreamerPipeline.release]
 */
@InternalStreamPackApi
fun StreamerPipeline.releaseBlocking(dispatcher: CoroutineDispatcher = Dispatchers.Default) =
    runBlocking(dispatcher) {
        release()
    }

/**
 * Audio output mode.
 */
enum class AudioInputMode {
    /**
     * The audio is pushed to the output.
     */
    PUSH,

    /**
     * The audio is pulled by the output. Only one output can consume audio.
     */
    CALLBACK,
}
