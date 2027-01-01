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
package io.github.thibaultbee.streampack.core.pipelines.inputs

import android.content.Context
import io.github.thibaultbee.streampack.core.elements.data.RawFrame
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoderInternal.IAsyncByteBufferInput.OnFrameRequestedListener
import io.github.thibaultbee.streampack.core.elements.interfaces.Releasable
import io.github.thibaultbee.streampack.core.elements.interfaces.Streamable
import io.github.thibaultbee.streampack.core.elements.processing.RawFramePullPush
import io.github.thibaultbee.streampack.core.elements.processing.audio.AudioFrameProcessor
import io.github.thibaultbee.streampack.core.elements.processing.audio.IAudioFrameProcessor
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioFrameSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.isStopped
import io.github.thibaultbee.streampack.core.elements.utils.ConflatedJob
import io.github.thibaultbee.streampack.core.elements.utils.extensions.close
import io.github.thibaultbee.streampack.core.elements.utils.pool.ByteBufferPool
import io.github.thibaultbee.streampack.core.elements.utils.pool.RawFramePool
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_AUDIO_PREPROCESSING
import io.github.thibaultbee.streampack.core.pipelines.IAudioDispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean


/**
 * The public interface for the audio input.
 * It provides access to the audio source, the audio processor, and the streaming state.
 */
interface IAudioInput {
    /**
     * Whether the audio input is streaming.
     */
    val isStreamingFlow: StateFlow<Boolean>

    /**
     * Whether the audio input is capturing.
     * Capturing means the audio source and processor are running but frames might not be pushed to the encoder.
     */
    val isCapturingFlow: StateFlow<Boolean>

    /**
     * The audio source.
     * It allows access to advanced audio settings.
     *
     * It is a shortcut to [IAudioFrameProcessor.isMuted]
     */
    var isMuted: Boolean
        get() = processor.isMuted
        set(value) {
            processor.isMuted = value
        }

    /**
     * The audio source
     */
    val sourceFlow: StateFlow<IAudioSource?>

    /**
     * The state of the current audio source: why it is not streaming (for example, another app
     * took the device) and whether it can recover. [SourceState.Idle] without a source.
     *
     * It follows the source set with [setSource]. Updated asynchronously: it can lag a little
     * behind [isStreamingFlow].
     */
    val sourceStateFlow: StateFlow<SourceState>

    /**
     * Sets a new audio source.
     *
     * @param audioSourceFactory The new audio source factory.
     */
    suspend fun setSource(audioSourceFactory: IAudioSource.Factory)

    /**
     * Starts the audio capture for dry-mode (does not push to encoders).
     */
    suspend fun startCapture()

    /**
     * Stops the audio capture.
     */
    suspend fun stopCapture()

    /**
     * Whether the audio input has a configuration.
     * It is true if the audio source has been configured.
     */
    val withConfig: Boolean

    /**
     * The audio processor for adding effects to the audio frames.
     */
    val processor: IAudioFrameProcessor
}

/**
 * Whether the pipeline has an audio source.
 */
val IAudioInput.withSource: Boolean
    get() = sourceFlow.value != null

/**
 * A internal class that manages an audio source and an audio processor.
 */
internal class AudioInput(
    private val context: Context,
    config: Config,
    private val dispatcherProvider: IAudioDispatcherProvider
) : IAudioInput {
    private val coroutineScope = CoroutineScope(dispatcherProvider.default)
    private var isStreamingJob = ConflatedJob()

    private var isReleaseRequested = AtomicBoolean(false)

    private val sourceMutex = Mutex()

    // SOURCE
    private var sourceInternalFlow = MutableStateFlow<IAudioSourceInternal?>(null)

    /**
     * The audio source.
     * It allows access to advanced audio settings.
     */
    override val sourceFlow: StateFlow<IAudioSource?> = sourceInternalFlow.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val sourceStateFlow: StateFlow<SourceState> = sourceInternalFlow
        .flatMapLatest { source -> source?.stateFlow ?: flowOf(SourceState.Idle) }
        .stateIn(coroutineScope, SharingStarted.Eagerly, SourceState.Idle)

    val frameRequestedListener: OnFrameRequestedListener
        get() {
            return if (port is CallbackAudioPort) {
                port.audioFrameRequestedListener
            } else {
                throw IllegalStateException("Audio frame requested listener is not supported in this mode: ${port::class.java}")
            }
        }

    // STATE
    /**
     * Whether the audio input is streaming.
     */
    override val isStreamingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    override val isCapturingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    // PROCESSOR
    private val bufferPool = ByteBufferPool(true)

    /**
     * The audio processor.
     */
    private val processorInternal = AudioFrameProcessor(bufferPool, dispatcherProvider.default)
    override val processor: IAudioFrameProcessor = processorInternal
    private val port = if (config is Config.Push) {
        PushAudioPort(
            processorInternal,
            { frame ->
                if (isStreamingFlow.value) {
                    config.onFrame(frame)
                } else {
                    frame.close()
                }
            },
            bufferPool,
            dispatcherProvider
        )
    } else {
        CallbackAudioPort(processorInternal) // No threading needed, called from encoder thread
    }

    // CONFIG

    /**
     * The audio source configuration.
     */
    val sourceConfigFlow: StateFlow<AudioSourceConfig?>
        field = MutableStateFlow<AudioSourceConfig?>(null)

    private val sourceConfig: AudioSourceConfig?
        get() = sourceConfigFlow.value

    override val withConfig: Boolean
        get() = sourceConfig != null

    /**
     * Sets a new audio source.
     *
     * @param audioSourceFactory The new audio source factory.
     */
    override suspend fun setSource(audioSourceFactory: IAudioSource.Factory) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released")
                }

                val previousAudioSource = sourceInternalFlow.value
                val isStreaming = isStreamingFlow.value || isCapturingFlow.value

                if (audioSourceFactory.isSourceEquals(previousAudioSource)) {
                    Logger.i(TAG, "Audio source is already set, skipping")
                    return@withContext
                }

                // Prepare new video source
                val newAudioSource = audioSourceFactory.create(context, dispatcherProvider)

                sourceConfig?.let { newAudioSource.configure(it) }
                if (isStreaming) {
                    startSource(newAudioSource)
                }

                port.setInput(newAudioSource)

                // Replace audio source
                sourceInternalFlow.emit(newAudioSource)

                // Stop previous audio source
                try {
                    previousAudioSource?.stopStream()
                    previousAudioSource?.release()
                } catch (t: Throwable) {
                    Logger.w(TAG, "setAudioSource: Can't stop previous audio source: ${t.message}")
                }
            }
        }
    }

    /**
     * Starts [audioSource], and stops the input when it stops by itself.
     *
     * A new collector is launched at each start because it always gets the current state first. A
     * collector that is kept between two starts may miss a source that stops right after its start:
     * a [StateFlow] skips the intermediate states.
     *
     * To call with [sourceMutex]: the collector waits for it before checking the input.
     */
    private suspend fun startSource(audioSource: IAudioSourceInternal) {
        audioSource.startStream()
        isStreamingJob += coroutineScope.launch {
            audioSource.stateFlow.filter { it.isStopped }.collect {
                sourceMutex.withLock {
                    // The input may have been stopped, or the source replaced, meanwhile
                    if (!isReleaseRequested.get()
                        && (isStreamingFlow.value || isCapturingFlow.value)
                        && (sourceInternalFlow.value === audioSource)
                        && audioSource.stateFlow.value.isStopped
                    ) {
                        Logger.i(TAG, "Audio source has been stopped.")
                        isStreamingFlow.emit(false)
                        isCapturingFlow.emit(false)
                        stopUnsafe("startSource")
                    }
                }
            }
        }
    }

    internal suspend fun setSourceConfig(newAudioSourceConfig: AudioSourceConfig) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released in lock")
                }

                if (sourceConfig == newAudioSourceConfig) {
                    Logger.i(
                        TAG,
                        "Audio source configuration is the same, skipping configuration"
                    )
                    return@withContext
                }
                require(!isStreamingFlow.value) { "Can't change audio source configuration while streaming" }

                try {
                    sourceInternalFlow.value?.let {
                        applySourceConfig(
                            it,
                            newAudioSourceConfig
                        )
                    } ?: Logger.w(
                        TAG,
                        "setAudioSourceConfig: Audio source is not set yet"
                    )
                    sourceConfigFlow.emit(newAudioSourceConfig)
                } catch (t: Throwable) {
                    sourceConfigFlow.emit(null)
                    throw t
                }
            }
        }
    }

    private suspend fun applySourceConfig(
        audioSource: IAudioSourceInternal,
        audioConfig: AudioSourceConfig
    ) {
        audioSource.configure(audioConfig)
    }

    internal suspend fun startStream() {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released in lock")
                }
                if (isStreamingFlow.value) {
                    Logger.w(TAG, "Stream is already running")
                    return@withContext
                }
                start("startStream")
                isStreamingFlow.emit(true)
            }
        }
    }

    override suspend fun startCapture() {
        require(port is PushAudioPort) { "Audio capture is not supported in this mode: ${port::class.java}" }

        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released in lock")
                }
                if (isCapturingFlow.value) {
                    Logger.w(TAG, "Capture is already running")
                    return@withContext
                }
                start("startCapture")
                isCapturingFlow.emit(true)
            }
        }
    }

    private suspend fun start(caller: String) {
        val source = requireNotNull(sourceInternalFlow.value) {
            "Audio source is not set yet"
        }
        if (!withConfig) {
            Logger.w(TAG, "Audio source configuration is not set yet")
        }
        startSource(source)
        try {
            port.startStream()
        } catch (t: Throwable) {
            Logger.w(
                TAG,
                "$caller: Can't start audio processor: ${t.message}"
            )
            source.stopStream()
            throw t
        }
    }

    internal suspend fun stopStream() {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "Input is released")
            return
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    Logger.w(TAG, "Input is released in lock")
                    return@withContext
                }
                if (!isStreamingFlow.value) {
                    Logger.w(TAG, "Stream is already stopped")
                    return@withContext
                }
                isStreamingFlow.emit(false)
                if (isCapturingFlow.value) {
                    Logger.w(TAG, "Stopping capture before stopping stream")
                    return@withContext
                }
                stopUnsafe("stopStream")
            }
        }
    }

    override suspend fun stopCapture() {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "Input is released")
            return
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    Logger.w(TAG, "Input is released in lock")
                    return@withContext
                }
                if (!isCapturingFlow.value) {
                    Logger.w(TAG, "Capture is already stopped")
                    return@withContext
                }
                isCapturingFlow.emit(false)
                if (isStreamingFlow.value) {
                    Logger.w(TAG, "Stopping stream before stopping capture")
                    return@withContext
                }
                stopUnsafe("stopCapture")
            }
        }
    }

    private suspend fun stopUnsafe(caller: String) {
        try {
            port.stopStream()
        } catch (t: Throwable) {
            Logger.w(
                TAG,
                "$caller: Can't stop audio processor: ${t.message}"
            )
        }
        try {
            sourceInternalFlow.value?.stopStream()
        } catch (t: Throwable) {
            Logger.w(
                TAG,
                "$caller: Can't stop audio source: ${t.message}"
            )
        }
    }

    internal suspend fun release() {
        if (isReleaseRequested.getAndSet(true)) {
            Logger.w(TAG, "Already released")
            return
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                isStreamingFlow.emit(false)
                try {
                    port.removeInput()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't remove audio processor input: ${t.message}"
                    )
                }
                try {
                    port.release()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't release audio processor: ${t.message}"
                    )
                }
                try {
                    sourceInternalFlow.value?.release()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't release audio source: ${t.message}"
                    )
                }

                try {
                    processorInternal.close()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't close audio processor: ${t.message}"
                    )
                }

                isStreamingJob.cancel()
            }
            coroutineScope.coroutineContext.cancelChildren()
        }
    }

    companion object {
        private const val TAG = "AudioInput"
    }

    internal sealed class Config {
        /**
         * @param onFrame receives each frame
         */
        internal data class Push(val onFrame: suspend (RawFrame) -> Unit) : Config()

        internal object Callback : Config()
    }
}

private sealed interface IAudioPort : Streamable, Releasable {
    suspend fun setInput(source: IAudioFrameSourceInternal)
    suspend fun removeInput()
}

private class PushAudioPort(
    audioFrameProcessor: AudioFrameProcessor,
    onFrame: suspend (RawFrame) -> Unit,
    bufferPool: ByteBufferPool,
    dispatcherProvider: IAudioDispatcherProvider
) : IAudioPort {
    private val processDispatcher = dispatcherProvider.createAudioDispatcher(
        1,
        THREAD_NAME_AUDIO_PREPROCESSING
    )
    private val audioPullPush = RawFramePullPush(
        audioFrameProcessor,
        onFrame,
        bufferPool,
        processDispatcher
    )

    override suspend fun setInput(source: IAudioFrameSourceInternal) {
        audioPullPush.setInput(source)
    }

    override suspend fun removeInput() {
        audioPullPush.removeInput()
    }

    override fun startStream() {
        audioPullPush.startStream()
    }

    override fun stopStream() {
        audioPullPush.stopStream()
    }

    override fun release() {
        audioPullPush.release()
        processDispatcher.close()
    }
}

private class CallbackAudioPort(private val audioFrameProcessor: AudioFrameProcessor) :
    IAudioPort {
    private val mutex = Mutex()
    private val pool = RawFramePool()

    private var source: IAudioFrameSourceInternal? = null

    var audioFrameRequestedListener: OnFrameRequestedListener =
        object : OnFrameRequestedListener {
            override suspend fun onFrameRequested(buffer: ByteBuffer): RawFrame {
                val frame = mutex.withLock {
                    val source = requireNotNull(source) {
                        "Audio frame requested listener is not set yet"
                    }
                    val timestampInUs = source.fillAudioFrame(buffer)
                    pool.get(buffer, timestampInUs)
                }
                return audioFrameProcessor.process(frame)
            }
        }

    override suspend fun setInput(source: IAudioFrameSourceInternal) {
        mutex.withLock {
            this.source = source
        }
    }

    override suspend fun removeInput() {
        mutex.withLock {
            this.source = null
        }
    }

    override fun startStream() = Unit

    override fun stopStream() = Unit

    override fun release() = Unit
}
