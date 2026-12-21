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
package io.github.thibaultbee.streampack.core.streamers.dual

import android.Manifest
import android.content.Context
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.processing.video.DefaultSurfaceProcessorFactory
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor.Factory
import io.github.thibaultbee.streampack.core.elements.sources.VideoSources
import io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.displayRotation
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.IConfigurableVideoEncodingPipelineOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.createEncodingOutput
import io.github.thibaultbee.streampack.core.streamers.AbstractStreamer
import io.github.thibaultbee.streampack.core.streamers.utils.mergeThrowableFlows
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.StateFlow

/**
 * Creates a [VideoOnlyDualStreamer] with the camera as video source and no audio source.
 *
 * The source is set in the background: this function returns at once. See
 * [VideoOnlyDualStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param cameraId the camera id to use. By default, it is the default camera.
 * @param firstEndpointFactory the [IEndpoint.Factory] implementation of the first output. By default, it is a [DynamicEndpointFactory].
 * @param secondEndpointFactory the [IEndpoint.Factory] implementation of the second output. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation to use to create the video processor. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */

@RequiresPermission(Manifest.permission.CAMERA)
fun cameraVideoOnlyDualStreamer(
    context: Context,
    cameraId: String = context.defaultCameraId,
    firstEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    secondEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = VideoOnlyDualStreamer(
    context = context,
    videoSource = VideoSources.camera(cameraId),
    firstEndpointFactory = firstEndpointFactory,
    secondEndpointFactory = secondEndpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * Creates a [VideoOnlyDualStreamer] with the screen as video source and no audio source.
 *
 * The source is set in the background: this function returns at once. See
 * [VideoOnlyDualStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param mediaProjection the media projection. It can be obtained with [MediaProjectionManager.getMediaProjection]. Don't forget to call [MediaProjection.stop] when you are done.
 * @param firstEndpointFactory the [IEndpoint.Factory] implementation of the first output. By default, it is a [DynamicEndpointFactory].
 * @param secondEndpointFactory the [IEndpoint.Factory] implementation of the second output. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation to use to create the video processor. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */

fun videoMediaProjectionVideoOnlyDualStreamer(
    context: Context,
    mediaProjection: MediaProjection,
    firstEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    secondEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = VideoOnlyDualStreamer(
    context = context,
    videoSource = VideoSources.screen(mediaProjection),
    firstEndpointFactory = firstEndpointFactory,
    secondEndpointFactory = secondEndpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * A [IDualStreamer] implementation for video only (without audio).
 *
 * Give its initial source to the constructor (for example, `videoSource =
 * VideoSources.camera(cameraId)`) or set it later. The constructor doesn't wait for the initial
 * source: it returns at once and sets it in the background. The streamer's own methods wait for it,
 * so a source set later is never replaced by an initial one. Call [awaitInitialized] before reading
 * [videoInput] directly or calling [first] or [second]. A failure to set an initial source is
 * reported in [throwableFlow]: the streamer stays usable, set another source to recover.
 *
 * @param context the application context
 * @param videoSource the initial video source (see [VideoSources]), or null to set it later
 * @param firstEndpointFactory the [IEndpoint.Factory] implementation of the first output. By default, it is a [DynamicEndpointFactory].
 * @param secondEndpointFactory the [IEndpoint.Factory] implementation of the second output. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation to use to create the video processor. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@OptIn(InternalStreamPackApi::class)
class VideoOnlyDualStreamer(
    context: Context,
    videoSource: IVideoSource.Factory? = null,
    firstEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    secondEndpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: Factory = DefaultSurfaceProcessorFactory(),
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
), IDualStreamer, IVideoDualStreamer {
    override val first: IConfigurableVideoEncodingPipelineOutput = pipeline.createEncodingOutput(
        endpointFactory = firstEndpointFactory,
        targetRotation = defaultRotation
    )
    override val second: IConfigurableVideoEncodingPipelineOutput = pipeline.createEncodingOutput(
        endpointFactory = secondEndpointFactory,
        targetRotation = defaultRotation
    )

    override val throwableFlow: StateFlow<Throwable?> = mergeThrowableFlows(
        coroutineScope,
        initializer.throwableFlow,
        pipeline.throwableFlow,
        first.throwableFlow,
        second.throwableFlow
    )
    override val isOpenFlow: StateFlow<Boolean> = anyOpenFlow(coroutineScope, first, second)

    override val videoInput: IVideoInput = pipeline.videoInput

    override suspend fun setVideoSource(videoSourceFactory: IVideoSource.Factory) =
        afterInit { videoInput.setSource(videoSourceFactory) }

    /**
     * Sets the target rotation.
     *
     * @param rotation the target rotation in [Surface] rotation ([Surface.ROTATION_0], ...)
     */
    override suspend fun setTargetRotation(@RotationValue rotation: Int) {
        first.setTargetRotation(rotation)
        second.setTargetRotation(rotation)
    }

    override suspend fun setVideoConfig(videoConfig: DualStreamerVideoConfig) =
        afterInit { setVideoCodecConfigs(first, second, videoConfig) }

    override suspend fun close() {
        first.close()
        second.close()
    }

    override suspend fun startStream() = afterInit { pipeline.startStream() }

    init {
        startInit() // Last: every property is set before the initial sources are
    }
}
