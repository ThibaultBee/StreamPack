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
package io.github.thibaultbee.streampack.core.pipelines.outputs.encoding

import android.content.Context
import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.data.RawFrame
import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.CodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.EncoderMode
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoder
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoderInternal
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.mediacodec.AudioEncoderConfig
import io.github.thibaultbee.streampack.core.elements.encoders.mediacodec.MediaCodecEncoder
import io.github.thibaultbee.streampack.core.elements.encoders.mediacodec.MediaCodecEncoderDispatchers
import io.github.thibaultbee.streampack.core.elements.encoders.mediacodec.VideoEncoderConfig
import io.github.thibaultbee.streampack.core.elements.encoders.rotateFromNaturalOrientation
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpointInternal
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.close
import io.github.thibaultbee.streampack.core.elements.utils.extensions.displayRotation
import io.github.thibaultbee.streampack.core.elements.utils.extensions.flush
import io.github.thibaultbee.streampack.core.elements.utils.extensions.sourceConfig
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_ENCODER_OUTPUT_PREFIX
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.outputs.IAsyncAudioPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.outputs.IAudioFrameSink
import io.github.thibaultbee.streampack.core.pipelines.outputs.IPipelineConnection
import io.github.thibaultbee.streampack.core.pipelines.outputs.ISyncAudioPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.outputs.SurfaceDescriptor
import io.github.thibaultbee.streampack.core.pipelines.outputs.isStreaming
import io.github.thibaultbee.streampack.core.regulator.controllers.IBitrateRegulatorController
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An implementation of [IEncodingPipelineOutputInternal] that manages encoding and endpoint for
 * audio and video.
 *
 * @param context The application context
 * @param connection The connection to the pipeline. The output has audio if it has an audio consumer,
 * and video if it has a video consumer.
 * @param endpointFactory The endpoint factory implementation
 * @param defaultRotation The default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param dispatcherProvider The dispatcher provider to use for coroutine dispatching
 */
@InternalStreamPackApi
internal class EncodingPipelineOutput(
    private val context: Context,
    private val connection: IPipelineConnection,
    endpointFactory: IEndpoint.Factory,
    @RotationValue defaultRotation: Int,
    private val dispatcherProvider: IDispatcherProvider
) : IEncodingPipelineOutputInternal, IAudioFrameSink {
    override val withAudio = connection.audio != null
    override val withVideo = connection.video != null

    private val coroutineScope = CoroutineScope(dispatcherProvider.default + SupervisorJob())
    private val coroutineDispatcher = dispatcherProvider.default

    /**
     * Mutex to avoid concurrent start/stop operations.
     */
    private val mutex = Mutex()
    private val openCloseMutex = Mutex()

    private val isReleaseRequested = AtomicBoolean(false)

    private var bitrateRegulatorController: IBitrateRegulatorController? = null
    override var bitrateRegulatorControllerFactory: IBitrateRegulatorController.Factory? = null
        set(value) {
            field = value
            if (isReleaseRequested.get()) {
                throw IllegalStateException("Output is released")
            }
            bitrateRegulatorController?.stop()
            bitrateRegulatorController =
                value?.newBitrateRegulatorController(this, dispatcherProvider.default)

            if (bitrateRegulatorController != null) {
                Logger.d(
                    TAG,
                    "Bitrate regulator controller added: ${bitrateRegulatorController!!.javaClass.simpleName}"
                )
                if (isStreaming) {
                    bitrateRegulatorController?.start()
                }
            } else {
                Logger.d(TAG, "Bitrate regulator controller removed")
            }
        }

    private var audioStreamId: Int? = null
    private var videoStreamId: Int? = null

    private val audioWriteMutex = Mutex()
    private val videoWriteMutex = Mutex()

    // INPUTS
    /**
     * The video encoder input surface registered to the pipeline.
     *
     * It is registered when the video encoder is configured or reset, and unregistered before the
     * video encoder is reset or released. It is only drawn into while streaming.
     */
    private var surface: SurfaceDescriptor? = null

    // ENCODERS
    private var audioInput: IEncoderInternal.ISyncByteBufferInput? = null

    private val audioOutputDispatcher =
        dispatcherProvider.createAudioDispatcher(1, THREAD_NAME_ENCODER_OUTPUT_PREFIX)
    private val audioEncoderDispatchers =
        MediaCodecEncoderDispatchers.createAudio(dispatcherProvider)

    private var audioEncoderInternal: IEncoderInternal? = null
        set(value) {
            audioInput = value?.input as? IEncoderInternal.ISyncByteBufferInput
            field = value
        }
    override val audioEncoder: IEncoder?
        get() = audioEncoderInternal

    private val videoOutputDispatcher =
        dispatcherProvider.createVideoDispatcher(1, THREAD_NAME_ENCODER_OUTPUT_PREFIX)
    private val videoEncoderDispatchers =
        MediaCodecEncoderDispatchers.createVideo(dispatcherProvider)

    private var audioOutputJob: Job? = null
    private var videoOutputJob: Job? = null

    private var videoEncoderInternal: IEncoderInternal? = null
    override val videoEncoder: IEncoder?
        get() = videoEncoderInternal

    // ENDPOINT
    private val endpointInternal: IEndpointInternal =
        endpointFactory.create(context, dispatcherProvider)
    override val endpoint: IEndpoint = endpointInternal

    /**
     * Keep the target rotation if it can't be applied immediately.
     * It will be applied when the stream is stopped.
     */
    @RotationValue
    private var pendingTargetRotation: Int? = null

    /**
     * The target rotation in [Surface] rotation ([Surface.ROTATION_0], ...)
     */
    @RotationValue
    var targetRotation = defaultRotation
        private set

    /**
     * Sets the target rotation..
     *
     * It is used to set the rotation of the video encoder.
     *
     * @param rotation The target rotation in [Surface] rotation ([Surface.ROTATION_0], ...)
     */
    override suspend fun setTargetRotation(@RotationValue rotation: Int) {
        if (!withVideo) {
            Logger.w(TAG, "Video is not enabled")
            return
        }
        withContextMutex {
            if (isStreaming) {
                Logger.w(
                    TAG,
                    "Can't change rotation to $rotation while streaming. Waiting for stopStream"
                )
                pendingTargetRotation = rotation
            } else {
                setTargetRotationInternal(rotation)
            }
        }
    }

    private val _throwableFlow = MutableStateFlow<Throwable?>(null)
    override val throwableFlow = _throwableFlow.asStateFlow()

    override val isOpenFlow: StateFlow<Boolean> = endpointInternal.isOpenFlow

    private val _isStreamingFlow = MutableStateFlow(false)
    override val isStreamingFlow = _isStreamingFlow.asStateFlow()

    /**
     * Manages error on stream.
     * Stops only stream.
     *
     * @param t triggered [Throwable]
     */
    private fun onInternalError(t: Throwable) {
        try {
            coroutineScope.launch {
                stopStream()
            }
        } catch (t: Throwable) {
            Logger.e(TAG, "onStreamError: Can't stop stream", t)
        } finally {
            Logger.e(TAG, "onStreamError: ${t.message}", t)
            _throwableFlow.tryEmit(t)
        }
    }

    private val audioEncoderListener = object : IEncoderInternal.IListener {
        override fun onError(t: Throwable) {
            onInternalError(t)
        }

        /**
         * Using a size will make the [Channel] release encoder frame instead of stalling it.
         */
        override val outputChannel =
            Channel<Frame>(AUDIO_ENCODER_CHANNEL_SIZE, onUndeliveredElement = {
                it.close()
                Logger.w(TAG, "Audio frame dropped")
            })
    }

    private val videoEncoderListener = object : IEncoderInternal.IListener {
        override fun onError(t: Throwable) {
            onInternalError(t)
        }

        /**
         * Using a size will make the [Channel] release encoder frame instead of stalling it.
         */
        override val outputChannel =
            Channel<Frame>(VIDEO_ENCODER_CHANNEL_SIZE, onUndeliveredElement = {
                it.close()
                Logger.w(TAG, "Video frame dropped")
            })
    }

    init {

        coroutineScope.launch {
            isStreamingFlow.collect { isStreaming ->
                if (isStreaming) {
                    bitrateRegulatorController?.start()
                } else {
                    bitrateRegulatorController?.stop()
                }
            }
        }

        if (withAudio) {
            audioOutputJob = coroutineScope.launch(audioOutputDispatcher) {
                // Audio
                audioEncoderListener.outputChannel.consumeEach { frame ->
                    try {
                        audioWriteMutex.withLock {
                            audioStreamId?.let { streamId ->
                                endpointInternal.write(frame, streamId)
                            }
                        } ?: Logger.w(TAG, "Audio frame received but audio stream is not set")
                    } catch (t: Throwable) {
                        onInternalError(t)
                    }
                }
            }
        }
        if (withVideo) {
            videoOutputJob = coroutineScope.launch(videoOutputDispatcher) {
                // Video
                videoEncoderListener.outputChannel.consumeEach { frame ->
                    try {
                        videoWriteMutex.withLock {
                            videoStreamId?.let { streamId ->
                                endpointInternal.write(frame, streamId)
                            }
                        } ?: Logger.w(TAG, "Video frame received but video stream is not set")
                    } catch (t: Throwable) {
                        onInternalError(t)
                    }
                }
            }
        }

        coroutineScope.launch {
            endpointInternal.isOpenFlow.filter { !it }.drop(1).collect { isOpen ->
                coroutineScope.launch { stopStream() }
            }
        }

        coroutineScope.launch {
            endpointInternal.throwableFlow.filterNotNull().collect { throwable ->
                _throwableFlow.tryEmit(throwable)
            }
        }
    }

    private val _audioCodecConfigFlow = MutableStateFlow<AudioCodecConfig?>(null)
    override val audioCodecConfigFlow = _audioCodecConfigFlow.asStateFlow()

    private val audioCodecConfig: AudioCodecConfig?
        get() = audioCodecConfigFlow.value

    override suspend fun setAudioCodecConfig(audioCodecConfig: AudioCodecConfig) {
        require(withAudio) { "Audio is not enabled" }
        withContextMutex {
            setAudioCodecConfigUnsafe(audioCodecConfig)
        }
    }

    private suspend fun setAudioCodecConfigUnsafe(audioCodecConfig: AudioCodecConfig) {
        require(!isStreaming) { "Can't change audio configuration while streaming" }

        if (this.audioCodecConfig == audioCodecConfig) {
            Logger.i(TAG, "Audio configuration is the same, skipping configuration")
            return
        }

        // Throws if the pipeline rejects the configuration
        connection.audio?.setSourceConfig(audioCodecConfig.sourceConfig)

        try {
            applyAudioCodecConfig(audioCodecConfig)
            _audioCodecConfigFlow.emit(audioCodecConfig)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                _audioCodecConfigFlow.emit(null)
                try {
                    connection.audio?.setSourceConfig(null)
                } catch (t2: Throwable) {
                    Logger.w(TAG, "Can't remove audio source config: ${t2.message}")
                }
            }
            throw t
        }
    }

    private suspend fun applyAudioCodecConfig(audioConfig: AudioCodecConfig) {
        try {
            audioEncoderInternal?.release()
            audioEncoderInternal = buildAudioEncoder(audioConfig).apply {
                configure()
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                audioEncoderInternal?.release()
                audioEncoderInternal = null
            }
            throw t
        }
    }

    private fun buildAudioEncoder(audioConfig: AudioCodecConfig): IEncoderInternal {
        val frameRequestedListener =
            (connection.audio as? IAsyncAudioPipelineConsumer)?.frameRequestedListener
        val mode = if (frameRequestedListener != null) {
            EncoderMode.ASYNC
        } else {
            EncoderMode.SYNC
        }
        val audioEncoder = MediaCodecEncoder(
            AudioEncoderConfig(audioConfig, mode),
            audioEncoderListener,
            dispatcherProvider.default,
            audioEncoderDispatchers
        )

        when (audioEncoder.input) {
            is MediaCodecEncoder.AsyncByteBufferInput -> {
                audioEncoder.input.listener = requireNotNull(frameRequestedListener) {
                    "Audio frame requested listener is not set"
                }
            }

            is MediaCodecEncoder.SyncByteBufferInput -> Unit

            else -> {
                throw UnsupportedOperationException("Unknown audio input type: ${audioEncoder.input}")
            }
        }

        return audioEncoder
    }

    override suspend fun invalidateAudioCodecConfig() {
        if (!withAudio) {
            return
        }
        withContextMutex {
            require(!isStreaming) { "Can't invalidate audio configuration while streaming" }

            withContext(NonCancellable) {
                _audioCodecConfigFlow.emit(null)
                try {
                    connection.audio?.setSourceConfig(null)
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't remove audio source config: ${t.message}")
                }
                try {
                    audioEncoderInternal?.release()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't release audio encoder: ${t.message}")
                }
                audioEncoderInternal = null
            }
        }
    }

    /**
     * Receives the audio frames from the pipeline, in push mode.
     *
     * Their configuration is the one this output set: the pipeline doesn't change it while the
     * audio input streams.
     */
    override suspend fun queueAudioFrame(frame: RawFrame) {
        /**
         * Avoid deadlock when trying to start/stop the stream.
         */
        if (!mutex.tryLock()) {
            Logger.e(TAG, "queueAudioFrame: not locked")
            frame.close()
            return
        }
        try {
            val input = try {
                requireNotNull(audioInput) { "Audio input is null" }
            } catch (t: Throwable) {
                frame.close()
                throw t
            }
            input.queueInputFrame(
                frame
            )
        } finally {
            mutex.unlock()
        }
    }


    private val _videoCodecConfigFlow = MutableStateFlow<VideoCodecConfig?>(null)
    override val videoCodecConfigFlow = _videoCodecConfigFlow.asStateFlow()

    private val videoCodecConfig: VideoCodecConfig?
        get() = videoCodecConfigFlow.value

    override suspend fun setVideoCodecConfig(videoCodecConfig: VideoCodecConfig) {
        require(withVideo) { "Video is not enabled" }
        withContextMutex {
            setVideoCodecConfigUnsafe(videoCodecConfig)
        }
    }

    private suspend fun setVideoCodecConfigUnsafe(videoCodecConfig: VideoCodecConfig) {
        require(!isStreaming) { "Can't change video configuration while streaming" }

        if (this.videoCodecConfig == videoCodecConfig) {
            Logger.i(TAG, "Video configuration is the same, skipping configuration")
            return
        }

        // Throws if the pipeline rejects the configuration
        connection.video?.setSourceConfig(videoCodecConfig.sourceConfig)

        try {
            applyVideoCodecConfig(videoCodecConfig)
            _videoCodecConfigFlow.emit(videoCodecConfig)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                _videoCodecConfigFlow.emit(null)
                try {
                    connection.video?.setSourceConfig(null)
                } catch (t2: Throwable) {
                    Logger.w(TAG, "Can't remove video source config: ${t2.message}")
                }
            }
            throw t
        }
    }

    private suspend fun applyVideoCodecConfig(videoConfig: VideoCodecConfig) {
        try {
            videoEncoderInternal = buildAndConfigureVideoEncoder(
                videoConfig, targetRotation
            )
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                videoEncoderInternal?.release()
                videoEncoderInternal = null
            }
            throw t
        }
    }

    private suspend fun buildAndConfigureVideoEncoder(
        videoConfig: VideoCodecConfig, @RotationValue targetRotation: Int
    ): IEncoderInternal {
        val rotatedVideoConfig =
            videoConfig.rotateFromNaturalOrientation(context, targetRotation)

        // Release codec instance, once the pipeline does not draw into its surface anymore
        videoEncoderInternal?.let { encoder ->
            unregisterVideoSurface()
            encoder.release()
        }

        // Prepare new codec instance
        val encoder = buildVideoEncoder(rotatedVideoConfig)
        try {
            encoder.configure()
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                encoder.release()
            }
            throw t
        }
        return encoder
    }

    /**
     * Registers an input surface the video encoder has created to the pipeline, disabled. Called
     * with [mutex].
     *
     * It does nothing if [encoder] is not the current video encoder anymore, or if [surface] is
     * not its current input surface anymore.
     *
     * @param surface the input surface
     * @param resolution the resolution of the encoder, rotated to the target rotation
     */
    private suspend fun registerVideoSurface(
        surface: Surface,
        resolution: Size
    ) {
        val descriptor = SurfaceDescriptor(
            surface,
            resolution,
            targetRotation,
            isEncoderInputSurface = true
        )
        connection.video?.addSurface(descriptor)
        this@EncodingPipelineOutput.surface = descriptor
    }

    /**
     * Unregisters the video encoder input surface from the pipeline.
     *
     * It returns once the pipeline will never draw into it again: the encoder can then be reset or
     * released.
     */
    private suspend fun unregisterVideoSurface() {
        val descriptor = surface ?: return
        surface = null
        try {
            connection.video?.removeSurface(descriptor.surface)
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't remove video surface: ${t.message}")
        }
    }

    private fun buildVideoEncoder(videoConfig: VideoCodecConfig): IEncoderInternal {
        val videoEncoder = MediaCodecEncoder(
            VideoEncoderConfig(
                videoConfig,
                EncoderMode.SURFACE
            ),
            videoEncoderListener,
            dispatcherProvider.default,
            videoEncoderDispatchers
        )

        when (videoEncoder.input) {
            is MediaCodecEncoder.SurfaceInput -> {
                videoEncoder.input.listener =
                    object : IEncoderInternal.ISurfaceInput.OnSurfaceUpdateListener {
                        /**
                         * Called when the encoder is configured or reset, with [mutex] held, or
                         * when it resets itself after an error.
                         *
                         * Started undispatched, the registration waits for [mutex] right away, so
                         * it runs before any later start or stop.
                         */
                        override fun onSurfaceUpdated(surface: Surface) {
                            coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                try {
                                    mutex.withLock {
                                        if (!isReleaseRequested.get()) {
                                            unregisterVideoSurface()
                                            registerVideoSurface(
                                                surface,
                                                videoConfig.resolution
                                            )
                                        }
                                    }
                                } catch (t: Throwable) {
                                    Logger.w(TAG, "Can't register video surface: ${t.message}")
                                }
                            }
                        }
                    }
            }

            else -> {
                throw UnsupportedOperationException("Unknown video input type: ${videoEncoder.input}")
            }
        }

        return videoEncoder
    }

    override suspend fun invalidateVideoCodecConfig() {
        if (!withVideo) {
            return
        }
        withContextMutex {
            require(!isStreaming) { "Can't invalidate video configuration while streaming" }

            withContext(NonCancellable) {
                _videoCodecConfigFlow.emit(null)
                try {
                    connection.video?.setSourceConfig(null)
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't remove video source config: ${t.message}")
                }
                unregisterVideoSurface()
                try {
                    videoEncoderInternal?.release()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't release video encoder: ${t.message}")
                }
                videoEncoderInternal = null
            }
        }
    }

    /**
     * Opens the output endpoint.
     *
     * @param descriptor Media descriptor to open
     */
    override suspend fun open(descriptor: MediaDescriptor) {
        withContext(coroutineDispatcher) {
            openCloseMutex.withLock {
                openUnsafe(descriptor)
            }
        }
    }

    private suspend fun openUnsafe(descriptor: MediaDescriptor) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Output is released")
        }
        endpointInternal.open(descriptor)
    }

    /**
     * Closes the streamer endpoint.
     */
    override suspend fun close() {
        withContext(coroutineDispatcher) {
            openCloseMutex.withLock {
                withContext(NonCancellable) {
                    closeUnsafe()
                }
            }
        }
    }

    private suspend fun closeUnsafe() {
        stopStream()
        endpointInternal.close()
    }

    /**
     * Starts audio and/or video streams without a concurrent lock.
     *
     * @see [stopStream]
     */
    private suspend fun startStreamUnsafe() {
        if (_isStreamingFlow.value) {
            Logger.i(TAG, "Stream is already running")
            return
        }
        require(isOpenFlow.value) { "Endpoint must be opened before starting stream" }
        require(withAudio || withVideo) { "At least one of audio or video must be set" }
        if (withAudio) {
            requireNotNull(audioCodecConfig) { "Audio configuration must be set" }
        }
        if (withVideo) {
            requireNotNull(videoCodecConfig) { "Video configuration must be set" }
        }

        try {
            val streams = mutableListOf<CodecConfig>()
            val orientedVideoConfig = videoCodecConfig?.let {
                /**
                 * We need to get oriented size for the muxer.
                 * For example, the [FlvMuxer] `onMetaData` event needs to know the oriented size.
                 */
                it.rotateFromNaturalOrientation(context, targetRotation).apply {
                    streams.add(this)
                }
            }

            audioCodecConfig?.let {
                streams.add(it)
            }

            val streamsIdMap = endpointInternal.addStreams(streams)
            orientedVideoConfig?.let {
                videoStreamId = streamsIdMap[it]
            }
            audioCodecConfig?.let { audioStreamId = streamsIdMap[it] }

            /**
             * Starts consuming audio and video: it starts the pipeline inputs if needed. It throws
             * if the pipeline can't feed this output (no source, incompatible configuration).
             * Audio frames received before the encoder is started are dropped.
             */
            if (withAudio) {
                when (val audio = requireNotNull(connection.audio)) {
                    is ISyncAudioPipelineConsumer -> audio.start(this)
                    is IAsyncAudioPipelineConsumer -> audio.start()
                    else -> throw UnsupportedOperationException("Unknown audio consumer: $audio")
                }
            }
            if (withVideo) {
                requireNotNull(connection.video).start()
            }

            /**
             * Encoders and endpoint start in parallel to start the stream faster. The endpoint
             * drops the frames it receives before it is ready.
             * In a structured scope, a failure of one start cancels the others and is rethrown.
             */
            coroutineScope {
                audioEncoderInternal?.let { launch { it.startStream() } }
                videoEncoderInternal?.let { launch { it.startStream() } }
                launch { endpointInternal.startStream() }
            }

            /**
             * The first keyframe may have been produced before the endpoint was ready. Ask for a
             * new one so the stream does not wait for the next GOP.
             */
            try {
                videoEncoderInternal?.requestKeyFrame()
            } catch (t: Throwable) {
                Logger.w(TAG, "Failed to request a key frame: ${t.message}")
            }

            /**
             * Draws into the encoder surface only now that the encoder is running: no frame is
             * queued into a codec that is not started.
             */
            if (withVideo) {
                val surface = requireNotNull(surface) { "Video surface is not registered" }
                requireNotNull(connection.video).setSurfaceEnabled(surface.surface, true)
            }

            _isStreamingFlow.emit(true)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                stopStreamUnsafe()
            }
            throw t
        }
    }

    /**
     * Starts audio and/or video streams.
     *
     * Before starting the stream, the endpoint must be opened with [open] and the audio and/or
     * video configuration must be set.
     *
     * @see [stopStream]
     */
    override suspend fun startStream() {
        withContextMutex {
            startStreamUnsafe()
        }
    }

    /**
     * Starts audio/video stream.
     *
     * Same as doing [open] and [startStream].
     *
     * @param descriptor The media descriptor to open
     */
    override suspend fun startStream(descriptor: MediaDescriptor) {
        withContext(coroutineDispatcher) {
            openCloseMutex.withLock {
                openUnsafe(descriptor)
                try {
                    startStream()
                } catch (t: Throwable) {
                    withContext(NonCancellable) {
                        closeUnsafe()
                    }
                    throw t
                }
            }
        }
    }

    /**
     * Stops audio/video stream.
     *
     * Internally, it resets audio and video recorders and encoders to get them ready for another
     * [startStream] session. It explains why preview could be restarted.
     *
     * @see [startStream]
     */
    override suspend fun stopStream() {
        withContext(coroutineDispatcher) {
            mutex.withLock {
                if (isReleaseRequested.get()) {
                    Logger.w(TAG, "Output is released")
                    return@withLock
                }
                withContext(NonCancellable) {
                    stopStreamUnsafe()
                }
            }
        }
    }

    /**
     * Stops audio/video and reset stream implementation.
     *
     * @see [stopStream]
     */
    private suspend fun stopStreamUnsafe() {
        if (!_isStreamingFlow.value) {
            Logger.i(TAG, "Stream is already stopped")
            return
        }

        _isStreamingFlow.emit(false)

        /**
         * Stops drawing into the encoder surface before the encoder is flushed. It returns once
         * the pipeline has finished any draw into it: a draw blocked on a slow encoder completes
         * because the encoder is still running.
         */
        surface?.let {
            try {
                connection.video?.setSurfaceEnabled(it.surface, false)
            } catch (t: Throwable) {
                Logger.w(TAG, "Can't disable video surface: ${t.message}")
            }
        }

        // Stops consuming audio and video: it stops the pipeline inputs if they are not needed
        if (withAudio) {
            try {
                connection.audio?.stop()
            } catch (t: Throwable) {
                Logger.w(TAG, "Can't stop consuming audio: ${t.message}")
            }
        }
        if (withVideo) {
            try {
                connection.video?.stop()
            } catch (t: Throwable) {
                Logger.w(TAG, "Can't stop consuming video: ${t.message}")
            }
        }

        stopStreamElements()
    }

    /**
     * Resets the video encoder for the next stream.
     *
     * The encoder input surface is unregistered before the reset. The encoder listener registers
     * the new one (see [buildVideoEncoder]).
     */
    private suspend fun resetVideoEncoder() {
        unregisterVideoSurface()

        val rotation = pendingTargetRotation
        pendingTargetRotation = null
        if ((rotation != null) && shouldUpdateRotation(rotation)) {
            // Rebuilds the encoder and registers its surface
            updateVideoEncoderForTransformation()
            return
        }

        // The encoder creates a new input surface: its listener registers it
        videoEncoderInternal?.reset()
    }

    /**
     * Stops audio/video stream implementation without a concurrent lock.
     *
     * @see [stopStream]
     */
    private suspend fun stopStreamElements() {
        // Wait for any ongoing writes to complete to avoid stopping encoders
        // while buffers are still actively being read (which causes SEGV_MAPERR)
        audioWriteMutex.withLock {
            audioStreamId = null
        }
        videoWriteMutex.withLock {
            videoStreamId = null
        }

        // Endpoint
        try {
            endpointInternal.stopStream()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't stop endpoint: ${t.message}")
        }

        // Encoders
        val audioEncoderJob = audioEncoderInternal?.let {
            coroutineScope.launch {
                try {
                    it.stopStream()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't stop audio encoder: ${t.message}")
                }

                // Flush remaining frames
                audioEncoderListener.outputChannel.flush()

                try {
                    it.reset()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't reset audio encoder: ${t.message}")
                }
            }
        }

        val videoEncoderJob = videoEncoderInternal?.let {
            coroutineScope.launch {
                try {
                    it.stopStream()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't stop video encoder: ${t.message}")
                }

                // Flush remaining frames
                videoEncoderListener.outputChannel.flush()

                try {
                    resetVideoEncoder()
                } catch (t: Throwable) {
                    Logger.w(TAG, "Can't reset video encoder: ${t.message}")
                }
            }
        }

        audioEncoderJob?.join()
        videoEncoderJob?.join()
    }

    private suspend fun releaseUnsafe() = withContext(NonCancellable) {
        _isStreamingFlow.emit(false)

        /**
         * Disconnects from the pipeline first: it removes the encoder surface (and waits for the
         * pipeline to stop drawing into it), stops consuming audio and video, and unregisters this
         * output. The encoders can then be released safely.
         */
        try {
            connection.close()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't close the pipeline connection: ${t.message}")
        }
        surface = null

        // Encoders
        try {
            audioEncoderInternal?.release()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't release audio encoder: ${t.message}")
        } finally {
            audioEncoderInternal = null
            audioEncoderListener.outputChannel.cancel()
        }

        try {
            videoEncoderInternal?.release()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't release video encoder: ${t.message}")
        } finally {
            videoEncoderInternal = null
            videoEncoderListener.outputChannel.cancel()
        }

        // Endpoint
        try {
            endpointInternal.release()
        } catch (t: Throwable) {
            Logger.w(TAG, "Can't release endpoint: ${t.message}")
        }

        // The output loops must not resume on a closed dispatcher.
        audioOutputJob?.cancelAndJoin()
        videoOutputJob?.cancelAndJoin()

        audioOutputDispatcher.close()
        audioEncoderDispatchers.release()
        videoOutputDispatcher.close()
        videoEncoderDispatchers.release()

        coroutineScope.cancel()
    }

    /**
     * Releases endpoint and encoders.
     */
    override suspend fun release() = withContext(coroutineDispatcher) {
        if (isReleaseRequested.getAndSet(true)) {
            Logger.w(TAG, "Already released")
            return@withContext
        }
        mutex.withLock {
            releaseUnsafe()
        }
        coroutineScope.cancel()
    }

    private suspend fun setTargetRotationInternal(@RotationValue newTargetRotation: Int) {
        if (shouldUpdateRotation(newTargetRotation)) {
            updateVideoEncoderForTransformation()
        }
    }

    private suspend fun updateVideoEncoderForTransformation() {
        val videoConfig = videoCodecConfig
        if (videoConfig != null) {
            applyVideoCodecConfig(videoConfig)
        }
    }

    /**
     * @return true if the target rotation has changed
     */
    private fun shouldUpdateRotation(@RotationValue newTargetRotation: Int): Boolean {
        return if (targetRotation != newTargetRotation) {
            targetRotation = newTargetRotation
            true
        } else {
            false
        }
    }

    /**
     * Executes a block with the [coroutineDispatcher] and the [mutex] locked.
     */
    private suspend fun withContextMutex(block: suspend () -> Unit) =
        withContext(coroutineDispatcher) {
            mutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Output is released")
                }
                block()
            }
        }

    override fun toString(): String {
        return "EncodingPipelineOutput(" +
                "withAudio=$withAudio, " +
                "withVideo=$withVideo, " +
                "isStreaming=$isStreaming, " +
                "audioCodecConfig=${audioCodecConfigFlow.value}, " +
                "videoCodecConfig=${videoCodecConfigFlow.value}, " +
                "targetRotation=$targetRotation, " +
                "isOpen=${isOpenFlow.value}, " +
                "bitrateRegulatorController=$bitrateRegulatorController" +
                ")"
    }

    companion object {
        private const val TAG = "EncodingPipelineOutput"

        private const val AUDIO_ENCODER_CHANNEL_SIZE =
            4 // This is an arbitrary value. It depends on the encoder, but 4 is a reasonable value based on real-world implementations.
        private const val VIDEO_ENCODER_CHANNEL_SIZE =
            4 // This is an arbitrary value. It depends on the encoder, but 4 is a reasonable value based on real-world implementations.
    }
}

/**
 * Creates an encoding output connected to the pipeline.
 *
 * Releasing the output removes it from the pipeline.
 *
 * @param withAudio whether the output has audio. If the [StreamerPipeline] does not have audio, it will be ignored.
 * @param withVideo whether the output has video. If the [StreamerPipeline] does not have video, it will be ignored.
 * @param endpointFactory the endpoint factory of the output
 * @param targetRotation the target rotation of the output in [Surface] rotation ([Surface.ROTATION_0], ...), or `null` for the current display rotation
 *
 * @return the output created
 */
@InternalStreamPackApi
fun StreamerPipeline.createEncodingOutput(
    withAudio: Boolean = this.withAudio,
    withVideo: Boolean = this.withVideo,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue targetRotation: Int? = null
): IConfigurableAudioVideoEncodingPipelineOutput {
    return createOutput(withAudio, withVideo) { connection, context, dispatcherProvider ->
        EncodingPipelineOutput(
            context,
            connection,
            endpointFactory,
            targetRotation ?: context.displayRotation,
            dispatcherProvider
        )
    }
}
