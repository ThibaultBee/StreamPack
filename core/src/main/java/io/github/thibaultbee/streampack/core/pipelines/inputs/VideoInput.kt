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
import android.graphics.Bitmap
import android.view.Surface
import androidx.annotation.IntRange
import io.github.thibaultbee.streampack.core.elements.interfaces.ISnapshotable
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessorInternal
import io.github.thibaultbee.streampack.core.elements.processing.video.SurfaceInputInfo
import io.github.thibaultbee.streampack.core.elements.processing.video.outputs.ISurfaceOutput
import io.github.thibaultbee.streampack.core.elements.processing.video.outputs.SurfaceOutput
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraSource
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.video.IPreviewableSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IReplaceableSurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.ISourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.ISurfaceOutputReplacer
import io.github.thibaultbee.streampack.core.elements.sources.video.ISurfaceSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.ConflatedJob
import io.github.thibaultbee.streampack.core.elements.utils.av.video.DynamicRangeProfile
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.outputs.SurfaceDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The public interface for the video input.
 * It provides access to the video source, the video processor, and the streaming state.
 */
interface IVideoInput : ISnapshotable {

    /**
     * Whether the video input is streaming.
     */
    val isStreamingFlow: StateFlow<Boolean>

    /**
     * The video source
     */
    val sourceFlow: StateFlow<IVideoSource?>

    /**
     * The state of the current video source: why it is not streaming (for example, another app
     * took the device) and whether it can recover. [SourceState.Idle] without a source.
     *
     * It follows the source set with [setSource]. Updated asynchronously: it can lag a little
     * behind [isStreamingFlow].
     */
    val sourceStateFlow: StateFlow<SourceState>

    /**
     * Mute the video stream.
     * The video stream will be replaced by a black screen.
     * It is a shortcut to [ISurfaceProcessor.isMuted]
     */
    var isMuted: Boolean
        get() = processor.isMuted
        set(value) {
            processor.isMuted = value
        }

    /**
     * Sets the video source.
     *
     * The previous video source will be released unless its preview is still running.
     */
    suspend fun setSource(videoSourceFactory: IVideoSource.Factory)

    /**
     * Whether the video input has a configuration.
     * It is true if the video source has been configured.
     */
    val withConfig: Boolean

    /**
     * The video processor for adding effects to the video frames.
     */
    val processor: ISurfaceProcessor
}

/**
 * Whether the pipeline has a video source.
 */
val IVideoInput.withSource: Boolean
    get() = sourceFlow.value != null

/**
 * A internal class that manages a video source and a video processor.
 */
internal class VideoInput(
    private val context: Context,
    private val surfaceProcessorFactory: ISurfaceProcessor.Factory,
    private val dispatcherProvider: IVideoDispatcherProvider,
    dynamicRangeProfileHint: DynamicRangeProfile = DynamicRangeProfile.sdr,
    private val onUpdateOutputSurface: suspend () -> List<VideoOutputSurface>
) : IVideoInput {
    private val coroutineScope = CoroutineScope(dispatcherProvider.default)
    private var isStreamingJob = ConflatedJob()

    private var isReleaseRequested = AtomicBoolean(false)

    private val sourceMutex = Mutex()

    override var processor: ISurfaceProcessorInternal =
        surfaceProcessorFactory.create(context, dynamicRangeProfileHint, dispatcherProvider)
        private set

    // SOURCE
    private val sourceInternalFlow = MutableStateFlow<IVideoSourceInternal?>(null)

    /**
     * The video source.
     * It allows advanced video settings.
     */
    override val sourceFlow: StateFlow<IVideoSource?> = sourceInternalFlow.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val sourceStateFlow: StateFlow<SourceState> = sourceInternalFlow
        .flatMapLatest { source -> source?.stateFlow ?: flowOf(SourceState.Idle) }
        .stateIn(coroutineScope, SharingStarted.Eagerly, SourceState.Idle)

    private val source: IVideoSourceInternal?
        get() = sourceInternalFlow.value

    // CONFIG

    /**
     * The video source configuration.
     */
    val sourceConfigFlow: StateFlow<VideoSourceConfig?>
        field = MutableStateFlow<VideoSourceConfig?>(null)

    private val sourceConfig: VideoSourceConfig?
        get() = sourceConfigFlow.value

    override val withConfig: Boolean
        get() = sourceConfig != null

    // STATE
    /**
     * Whether the video input is streaming.
     */
    override val isStreamingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    override suspend fun setSource(videoSourceFactory: IVideoSource.Factory) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released")
                }
                val previousVideoSource = sourceInternalFlow.value
                val isStreaming = previousVideoSource?.stateFlow?.value?.isStreaming ?: false

                if (videoSourceFactory.isSourceEquals(previousVideoSource)) {
                    Logger.i(TAG, "Video source is already set, skipping")
                    return@withContext
                }

                sourceConfig?.let {
                    require(videoSourceFactory.isConfigurationSupported(context, it)) {
                        "Video source $videoSourceFactory does not support configuration: $it"
                    }
                }

                // Read before the camera release below: a released camera source has no output.
                val previousSurface = (previousVideoSource as? ISurfaceSourceInternal)?.getOutput()

                if ((previousVideoSource is CameraSource) && (videoSourceFactory is CameraSourceFactory)) {
                    /**
                     * It is not possible to have 2 camera sources at the same time because of
                     * camera2 API. If the new video source is a camera source and the current one
                     * is a camera source, we release the current one ASAP.
                     */
                    try {
                        previousVideoSource.stopStream()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't stop previous video source: ${t.message}"
                        )
                    }
                    try {
                        previousVideoSource.release()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't release previous video source: ${t.message}"
                        )
                    }
                }

                // Prepare new video source
                val newVideoSource = videoSourceFactory.create(context, dispatcherProvider)

                sourceConfig?.let {
                    newVideoSource.configure(it)
                    addSourceSurface(
                        it,
                        processor,
                        newVideoSource
                    )
                } ?: Logger.w(
                    TAG, "Video source configuration is not set"
                )

                // Start new video source
                if (isStreaming) {
                    Logger.e(TAG, "Starting new video source streaming")
                    try {
                        previousVideoSource.stopStream()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't stop previous video source: ${t.message}"
                        )
                    }

                    try {
                        newVideoSource.startStream()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't start new video source: ${t.message}."
                        )
                        throw t
                    }
                }

                isStreamingJob += coroutineScope.launch {
                    newVideoSource.stateFlow.map { it.isStreaming }.distinctUntilChanged().collect { isStreaming ->
                        if ((!isStreaming) && isStreamingFlow.value) {
                            Logger.i(TAG, "Video source has been stopped.")
                            try {
                                stopStream()
                            } catch (_: Throwable) {
                                // Nothing to do, input might be already released
                            }
                        }
                    }
                }

                // Gets and resets output surface from previous video source.
                if (previousVideoSource is ISurfaceSourceInternal) {
                    try {
                        previousVideoSource.resetOutput()
                        previousSurface?.let { processor.removeInputSurface(it) }
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't reset previous video source output surface: ${t.message}"
                        )
                    }
                }

                val isPreviewing =
                    (previousVideoSource as? IPreviewableSource)?.isPreviewingFlow?.value
                        ?: false
                /**
                 * Release previous video source only if it's not previewing.
                 * If it's previewing, it will be released when preview is stopped.
                 */
                if (!isPreviewing) {
                    try {
                        previousVideoSource?.release()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "setVideoSource: Can't release previous video source: ${t.message}"
                        )
                    }
                }

                // Replace video source
                sourceInternalFlow.emit(newVideoSource)
            }
        }
    }


    suspend fun setSourceConfig(newVideoSourceConfig: VideoSourceConfig) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released")
                }
                if (sourceConfig == newVideoSourceConfig) {
                    Logger.i(
                        TAG,
                        "Video source configuration is the same, skipping configuration"
                    )
                    return@withContext
                }
                require(!isStreamingFlow.value) { "Can't change video source configuration while streaming" }

                try {
                    applySourceConfig(
                        sourceConfig,
                        newVideoSourceConfig
                    )
                    sourceConfigFlow.emit(newVideoSourceConfig)
                } catch (t: Throwable) {
                    sourceConfigFlow.emit(null)
                    throw t
                }
            }
        }
    }

    private suspend fun applySourceConfig(
        previousVideoConfig: VideoSourceConfig?, videoConfig: VideoSourceConfig
    ) {
        val videoSourceInternal = sourceInternalFlow.value
        videoSourceInternal?.configure(videoConfig)

        val outputSurface =
            if (videoSourceInternal is ISurfaceSourceInternal) videoSourceInternal.getOutput() else null
        val currentSurfaceProcessor = processor
        if (previousVideoConfig?.dynamicRangeProfile != videoConfig.dynamicRangeProfile) {
            releaseSurfaceProcessor()
            processor = buildSurfaceProcessor(videoConfig)
        } else if (previousVideoConfig.resolution != videoConfig.resolution) {
            outputSurface?.let {
                if (videoSourceInternal is ISurfaceSourceInternal) {
                    videoSourceInternal.resetOutput()
                }
                currentSurfaceProcessor.removeInputSurface(it)
                addSourceSurface(
                    videoConfig,
                    currentSurfaceProcessor,
                    videoSourceInternal
                )
            }
        }
    }

    private suspend fun addSourceSurface(
        videoSourceConfig: VideoSourceConfig,
        surfaceProcessor: ISurfaceProcessorInternal,
        videoSource: IVideoSourceInternal? = sourceInternalFlow.value,
    ) {
        // Adds surface processor input
        if (videoSource is ISurfaceSourceInternal) {
            val surface = surfaceProcessor.createInputSurface(
                buildInputInfo(videoSource.infoProvider, videoSourceConfig),
                videoSource.timebase
            )
            if (videoSource is IReplaceableSurfaceSourceInternal) {
                videoSource.outputReplacer = ISurfaceOutputReplacer { infoProvider, switchOutput ->
                    replaceSourceSurface(videoSource, infoProvider, switchOutput)
                }
            }
            videoSource.setOutput(surface)
        } else {
            Logger.w(TAG, "Video source is not a surface source")
        }
    }

    /**
     * Moves a source that changes while it streams to a new input surface.
     *
     * The info belongs to the input surface: the frames of the previous surface keep the previous
     * one.
     *
     * @param switchOutput see [ISurfaceOutputReplacer.replaceOutput]
     */
    private suspend fun replaceSourceSurface(
        videoSource: ISurfaceSourceInternal,
        infoProvider: ISourceInfoProvider,
        switchOutput: suspend (Surface) -> Unit
    ) {
        sourceMutex.withLock {
            val sourceConfig = sourceConfig
            val previousSurface = videoSource.getOutput()
            if (isReleaseRequested.get() || (source !== videoSource)
                || (sourceConfig == null) || (previousSurface == null)
            ) {
                Logger.w(TAG, "Video source is not used anymore or has no output, skipping")
                return
            }

            /**
             * The processor only quits its thread once all its input surfaces are removed: none
             * must be left behind if the source is released meanwhile.
             */
            withContext(NonCancellable) {
                val newSurface = processor.createInputSurface(
                    buildInputInfo(infoProvider, sourceConfig),
                    videoSource.timebase
                )
                try {
                    switchOutput(newSurface)
                } catch (t: Throwable) {
                    processor.removeInputSurface(newSurface)
                    throw t
                }
                processor.removeInputSurface(previousSurface)
            }
        }
    }

    private fun buildInputInfo(
        infoProvider: ISourceInfoProvider,
        videoSourceConfig: VideoSourceConfig
    ) = SurfaceInputInfo(
        infoProvider.getSurfaceSize(videoSourceConfig.resolution),
        infoProvider
    )

    private suspend fun buildSurfaceProcessor(videoSourceConfig: VideoSourceConfig): ISurfaceProcessorInternal {
        val newSurfaceProcessor =
            surfaceProcessorFactory.create(
                context,
                videoSourceConfig.dynamicRangeProfile,
                dispatcherProvider
            )
        // Re-adds source surface
        try {
            addSourceSurface(videoSourceConfig, newSurfaceProcessor)
        } catch (t: Throwable) {
            // E.g. renderer failed to initialize: do not leak the processor thread.
            try {
                newSurfaceProcessor.release()
            } catch (releaseError: Throwable) {
                t.addSuppressed(releaseError)
            }
            throw t
        }

        // Re-adds output surfaces to the new processor (`processor` is still the previous one)
        addOutputSurfacesUnsafe(newSurfaceProcessor)

        return newSurfaceProcessor
    }

    /**
     * Takes a snapshot of the current video frame.
     *
     * It starts the video source if needed.
     *
     * The snapshot is returned as a [Bitmap].
     */
    override suspend fun takeSnapshot(
        @IntRange(
            from = 0,
            to = 359
        ) rotationDegrees: Int
    ): Bitmap {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }
        return withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    throw IllegalStateException("Input is released")
                }
                val processor = processor as? ISnapshotable?
                    ?: throw IllegalStateException("Processor is not a snapshotable")

                startStreamForBlockUnsafe {
                    processor.takeSnapshot(rotationDegrees)
                }
            }
        }
    }

    /**
     * Creates a surface output for the given surface.
     *
     * Use it for additional processing.
     *
     * It does not depend on the source: the source info comes with each frame, from its input
     * surface.
     *
     * @param outputSurface the output surface to draw into
     */
    private fun buildSurfaceOutput(outputSurface: VideoOutputSurface): ISurfaceOutput {
        return SurfaceOutput(
            outputSurface.descriptor,
            outputSurface.isEnabled,
            outputSurface.isMirroringRequired
        )
    }

    /**
     * Adds an output surface to the processor.
     *
     * If the source configuration is not set yet, the surface is not added now: it will be added
     * from [onUpdateOutputSurface] once it is set, with the processor built for it.
     */
    internal suspend fun addOutputSurface(outputSurface: VideoOutputSurface) {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }

        sourceMutex.withLock {
            if (isReleaseRequested.get()) {
                throw IllegalStateException("Input is released")
            }
            if (!withConfig) {
                Logger.w(TAG, "Video source configuration is not set, can't add output surface")
                return
            }
            addOutputSurfaceUnsafe(buildSurfaceOutput(outputSurface))
        }
    }

    internal suspend fun addOutputSurfaceUnsafe(
        output: ISurfaceOutput,
        surfaceProcessor: ISurfaceProcessorInternal = processor
    ) {
        try {
            surfaceProcessor.addOutputSurface(output)
        } catch (t: Throwable) {
            Logger.w(TAG, "addOutputSurface: Can't add output surface: ${t.message}")
        }
    }

    private suspend fun addOutputSurfacesUnsafe(surfaceProcessor: ISurfaceProcessorInternal) {
        onUpdateOutputSurface().forEach { outputSurface ->
            addOutputSurfaceUnsafe(buildSurfaceOutput(outputSurface), surfaceProcessor)
        }
    }

    /**
     * Removes an output surface.
     *
     * Returns once the processor will never draw into [surface] again.
     */
    internal suspend fun removeOutputSurface(surface: Surface) {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "removeOutputSurface: input is released")
            return
        }
        sourceMutex.withLock {
            if (isReleaseRequested.get()) {
                Logger.w(TAG, "removeOutputSurface: input is released")
                return
            }
            processor.removeOutputSurface(surface)
        }
    }

    /**
     * Enables or disables drawing into an output surface.
     *
     * Returns once the processor has applied it: when [isEnabled] is `false`, no draw into
     * [surface] is in progress and none will start.
     */
    internal suspend fun setOutputSurfaceEnabled(surface: Surface, isEnabled: Boolean) {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "setOutputSurfaceEnabled: input is released")
            return
        }
        sourceMutex.withLock {
            if (isReleaseRequested.get()) {
                Logger.w(TAG, "setOutputSurfaceEnabled: input is released")
                return
            }
            processor.setOutputSurfaceEnabled(surface, isEnabled)
        }
    }

    private suspend fun startStreamUnsafe() {
        val source =
            requireNotNull(source) { "Video source must be set before starting stream" }
        if (isStreamingFlow.value) {
            Logger.w(TAG, "Stream is already running")
            return
        }
        if (!withConfig) {
            Logger.w(TAG, "Video source config is not set")
        }
        source.startStream()
    }

    /**
     * Starts the stream, executes the given block, then stops the stream.
     *
     * If the stream was already running, it will not be stopped after the block.
     */
    private suspend fun <T> startStreamForBlockUnsafe(block: suspend () -> T): T {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }
        val wasStreaming = isStreamingFlow.value
        if (!wasStreaming) {
            startStreamUnsafe()
        }
        return try {
            block()
        } finally {
            if (!wasStreaming) {
                stopStreamUnsafe()
            }
        }
    }

    suspend fun startStream() {
        if (isReleaseRequested.get()) {
            throw IllegalStateException("Input is released")
        }
        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                startStreamUnsafe()
                isStreamingFlow.emit(true)
            }
        }
    }

    private suspend fun stopStreamUnsafe() {
        try {
            val videoSource = sourceInternalFlow.value
            videoSource?.stopStream()
            if (videoSource is ISurfaceSourceInternal) {
                videoSource.getOutput()?.let {
                    /**
                     * Reset timebase to video source timebase to avoid timebase mismatch when
                     * the device is locked.
                     * This will reset the internally the [io.github.thibaultbee.streampack.core.elements.utils.time.VideoTimebaseConverter]
                     */
                    processor.setTimebase(it, videoSource.timebase)
                } ?: Logger.w(TAG, "stopStream: Video source output surface is null")
            }
        } catch (t: Throwable) {
            Logger.w(TAG, "stopStream: Can't stop video source: ${t.message}")
        }
    }

    suspend fun stopStream() {
        if (isReleaseRequested.get()) {
            Logger.w(TAG, "Input is released")
            return
        }
        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                if (isReleaseRequested.get()) {
                    Logger.w(TAG, "Input is released")
                    return@withContext
                }
                isStreamingFlow.emit(false)
                stopStreamUnsafe()
            }
        }
    }

    private suspend fun releaseSurfaceProcessor() {
        val videoSource = sourceInternalFlow.value
        if (videoSource is ISurfaceSourceInternal) {
            videoSource.getOutput()?.let {
                processor.removeInputSurface(it)
            }
        }
        processor.removeAllOutputSurfaces()
        processor.release()
    }

    suspend fun release() {
        if (isReleaseRequested.getAndSet(true)) {
            Logger.w(TAG, "Already released")
            return
        }

        withContext(dispatcherProvider.default) {
            sourceMutex.withLock {
                isStreamingFlow.emit(false)
                try {
                    releaseSurfaceProcessor()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't release surface processor: ${t.message}"
                    )
                }
                val videoSource = sourceInternalFlow.value
                if (videoSource is ISurfaceSourceInternal) {
                    try {
                        videoSource.resetOutput()
                    } catch (t: Throwable) {
                        Logger.w(
                            TAG,
                            "release: Can't release video source output surface: ${t.message}"
                        )
                    }
                }
                try {
                    videoSource?.release()
                } catch (t: Throwable) {
                    Logger.w(
                        TAG,
                        "release: Can't release video source: ${t.message}"
                    )
                }

                isStreamingJob.cancel()
            }
            coroutineScope.coroutineContext.cancelChildren()
        }
    }

    companion object {
        private const val TAG = "VideoInput"
    }
}

/**
 * An output surface of the [VideoInput].
 *
 * @param descriptor the surface and its properties
 * @param isMirroringRequired whether the frames must be mirrored
 * @param isEnabled whether frames are drawn into the surface
 */
internal data class VideoOutputSurface(
    val descriptor: SurfaceDescriptor,
    val isMirroringRequired: Boolean,
    val isEnabled: Boolean
)
