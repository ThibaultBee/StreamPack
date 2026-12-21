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
package io.github.thibaultbee.streampack.core.streamers.single

import android.Manifest
import android.content.Context
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoder
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.processing.video.DefaultSurfaceProcessorFactory
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor
import io.github.thibaultbee.streampack.core.elements.sources.VideoSources
import io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.displayRotation
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.createEncodingOutput
import io.github.thibaultbee.streampack.core.regulator.controllers.IBitrateRegulatorController
import io.github.thibaultbee.streampack.core.streamers.AbstractStreamer
import io.github.thibaultbee.streampack.core.streamers.infos.IConfigurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.configurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.infoOrFrom
import io.github.thibaultbee.streampack.core.streamers.utils.mergeThrowableFlows
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.StateFlow

/**
 * Creates a [VideoOnlySingleStreamer] with the camera as video source and no audio source.
 *
 * The source is set in the background: this function returns at once. See
 * [VideoOnlySingleStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param cameraId the camera id to use. By default, it is the default camera.
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */

@RequiresPermission(Manifest.permission.CAMERA)
fun cameraVideoOnlySingleStreamer(
    context: Context,
    cameraId: String = context.defaultCameraId,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = VideoOnlySingleStreamer(
    context = context,
    videoSource = VideoSources.camera(cameraId),
    endpointFactory = endpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * Creates a [VideoOnlySingleStreamer] with the screen as video source and no audio source.
 *
 * The source is set in the background: this function returns at once. See
 * [VideoOnlySingleStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param mediaProjection the media projection. It can be obtained with [MediaProjectionManager.getMediaProjection]. Don't forget to call [MediaProjection.stop] when you are done.
 * @param endpointFactory the [IEndpoint.Factory] implementation
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */

fun videoMediaProjectionVideoOnlySingleStreamer(
    context: Context,
    mediaProjection: MediaProjection,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = VideoOnlySingleStreamer(
    context = context,
    videoSource = VideoSources.screen(mediaProjection),
    endpointFactory = endpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * A [ISingleStreamer] implementation for video only (without audio).
 *
 * Give its initial source to the constructor (for example, `videoSource =
 * VideoSources.camera(cameraId)`) or set it later. The constructor doesn't wait for the initial
 * source: it returns at once and sets it in the background. The streamer's own methods wait for it,
 * so a source set later is never replaced by an initial one. Call [awaitInitialized] before reading
 * [videoInput] directly. A failure to set an initial source is reported in [throwableFlow]: the
 * streamer stays usable, set another source to recover.
 *
 * @param context the application context
 * @param videoSource the initial video source (see [VideoSources]), or null to set it later
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@OptIn(InternalStreamPackApi::class)
class VideoOnlySingleStreamer(
    context: Context,
    videoSource: IVideoSource.Factory? = null,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) : AbstractStreamer(
    pipeline = StreamerPipeline(
        context = context,
        withAudio = false,
        withVideo = true,
        surfaceProcessorFactory = surfaceProcessorFactory,
        dispatcherProvider = dispatcherProvider
    ),
    dispatcherProvider = dispatcherProvider,
    audioSource = null,
    videoSource = videoSource
), ISingleStreamer, IVideoSingleStreamer {
    private val pipelineOutput = pipeline.createEncodingOutput(
        endpointFactory = endpointFactory,
        targetRotation = defaultRotation
    )

    override val throwableFlow: StateFlow<Throwable?> =
        mergeThrowableFlows(
            coroutineScope,
            initializer.throwableFlow,
            pipeline.throwableFlow,
            pipelineOutput.throwableFlow
        )
    override val isOpenFlow: StateFlow<Boolean> = pipelineOutput.isOpenFlow

    override val endpoint: IEndpoint
        get() = pipelineOutput.endpoint
    override val info: IConfigurationInfo
        get() = configurationInfo(endpoint.info, videoInput)

    override val videoConfigFlow: StateFlow<VideoConfig?> = pipelineOutput.videoCodecConfigFlow
    override val videoEncoder: IEncoder?
        get() = pipelineOutput.videoEncoder
    override val videoInput: IVideoInput = pipeline.videoInput

    override suspend fun setVideoSource(videoSourceFactory: IVideoSource.Factory) =
        afterInit { videoInput.setSource(videoSourceFactory) }

    /**
     * Sets the target rotation.
     *
     * @param rotation the target rotation in [Surface] rotation ([Surface.ROTATION_0], ...)
     */
    override suspend fun setTargetRotation(@RotationValue rotation: Int) =
        pipelineOutput.setTargetRotation(rotation)

    override suspend fun setVideoConfig(videoConfig: VideoConfig) =
        afterInit { pipelineOutput.setVideoCodecConfig(videoConfig) }

    override fun getInfo(descriptor: MediaDescriptor) =
        configurationInfo(endpoint.infoOrFrom(descriptor), videoInput)

    override suspend fun open(descriptor: MediaDescriptor) =
        afterInit { pipelineOutput.open(descriptor) }

    override suspend fun close() = pipelineOutput.close()

    override suspend fun startStream() = afterInit { pipelineOutput.startStream() }

    override suspend fun startStream(descriptor: MediaDescriptor) =
        afterInit { pipelineOutput.startStream(descriptor) }

    override var bitrateRegulatorControllerFactory: IBitrateRegulatorController.Factory?
        get() = pipelineOutput.bitrateRegulatorControllerFactory
        set(value) {
            pipelineOutput.bitrateRegulatorControllerFactory = value
        }

    init {
        startInit() // Last: every property is set before the initial sources are
    }
}