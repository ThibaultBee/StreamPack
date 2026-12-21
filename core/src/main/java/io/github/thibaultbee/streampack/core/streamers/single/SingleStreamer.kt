/*
 * Copyright (C) 2021 Thibault B.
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
import android.os.Build
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoder
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.processing.video.DefaultSurfaceProcessorFactory
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor
import io.github.thibaultbee.streampack.core.elements.sources.AudioSources
import io.github.thibaultbee.streampack.core.elements.sources.AudioVideoSources
import io.github.thibaultbee.streampack.core.elements.sources.VideoSources
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId
import io.github.thibaultbee.streampack.core.elements.sources.microphone.MicrophoneSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.elements.utils.extensions.displayRotation
import io.github.thibaultbee.streampack.core.pipelines.AudioInputMode
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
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
 * Creates a [SingleStreamer] with the camera as video source and an audio source (by default, the microphone).
 *
 * The sources are set in the background: this function returns at once. See
 * [SingleStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param cameraId the camera id to use. By default, it is the default camera.
 * @param audioSourceFactory the audio source factory. By default, it is the default microphone source factory. If set to null, you will have to set it later explicitly.
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@RequiresPermission(Manifest.permission.CAMERA)
fun cameraSingleStreamer(
    context: Context,
    cameraId: String = context.defaultCameraId,
    audioSourceFactory: IAudioSource.Factory? = MicrophoneSourceFactory(),
    audioInputMode: AudioInputMode = AudioInputMode.CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = SingleStreamer(
    context = context,
    audioSource = audioSourceFactory,
    videoSource = VideoSources.camera(cameraId),
    audioInputMode = audioInputMode,
    endpointFactory = endpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * Creates a [SingleStreamer] with the screen as video source and audio playback as audio source.
 *
 * The sources are set in the background: this function returns at once. See
 * [SingleStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param mediaProjection the media projection. It can be obtained with [MediaProjectionManager.getMediaProjection]. Don't forget to call [MediaProjection.stop] when you are done.
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@RequiresApi(Build.VERSION_CODES.Q)
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
fun audioVideoMediaProjectionSingleStreamer(
    context: Context,
    mediaProjection: MediaProjection,
    audioInputMode: AudioInputMode = AudioInputMode.CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
): SingleStreamer {
    val sources = AudioVideoSources.screen(mediaProjection)
    return SingleStreamer(
        context = context,
        audioSource = sources.audioSourceFactory,
        videoSource = sources.videoSourceFactory,
        audioInputMode = audioInputMode,
        endpointFactory = endpointFactory,
        defaultRotation = defaultRotation,
        surfaceProcessorFactory = surfaceProcessorFactory,
        dispatcherProvider = dispatcherProvider
    )
}

/**
 * Creates a [SingleStreamer] with the screen as video source and an audio source (by default, the microphone).
 *
 * The sources are set in the background: this function returns at once. See
 * [SingleStreamer.awaitInitialized].
 *
 * @param context the application context
 * @param mediaProjection the media projection. It can be obtained with [MediaProjectionManager.getMediaProjection]. Don't forget to call [MediaProjection.stop] when you are done.
 * @param audioSourceFactory the audio source factory. By default, it is the default microphone source factory. If set to null, you will have to set it later explicitly.
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
fun videoMediaProjectionSingleStreamer(
    context: Context,
    mediaProjection: MediaProjection,
    audioSourceFactory: IAudioSource.Factory? = MicrophoneSourceFactory(),
    audioInputMode: AudioInputMode = AudioInputMode.CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) = SingleStreamer(
    context = context,
    audioSource = audioSourceFactory,
    videoSource = VideoSources.screen(mediaProjection),
    audioInputMode = audioInputMode,
    endpointFactory = endpointFactory,
    defaultRotation = defaultRotation,
    surfaceProcessorFactory = surfaceProcessorFactory,
    dispatcherProvider = dispatcherProvider
)

/**
 * A [ISingleStreamer] implementation for both audio and video.
 *
 * Give its initial sources to the constructor (for example, `videoSource =
 * VideoSources.camera(cameraId), audioSource = AudioSources.microphone()`) or set them later. The
 * constructor doesn't wait for the initial sources: it returns at once and sets them in the
 * background. The streamer's own methods wait for them, so a source set later is never replaced by
 * an initial one. Call [awaitInitialized] before reading [audioInput] or [videoInput] directly. A
 * failure to set an initial source is reported in [throwableFlow]: the streamer stays usable, set
 * another source to recover.
 *
 * @param context the application context
 * @param audioSource the initial audio source (see [AudioSources]), or null to set it later
 * @param videoSource the initial video source (see [VideoSources]), or null to set it later
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param defaultRotation the default rotation in [Surface] rotation ([Surface.ROTATION_0], ...). By default, it is the current device orientation.
 * @param surfaceProcessorFactory the [ISurfaceProcessor.Factory] implementation. By default, it is a [DefaultSurfaceProcessorFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@OptIn(InternalStreamPackApi::class)
class SingleStreamer(
    context: Context,
    audioSource: IAudioSource.Factory? = null,
    videoSource: IVideoSource.Factory? = null,
    audioInputMode: AudioInputMode = AudioInputMode.CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    @RotationValue defaultRotation: Int = context.displayRotation,
    surfaceProcessorFactory: ISurfaceProcessor.Factory = DefaultSurfaceProcessorFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) : AbstractStreamer(
    pipeline = StreamerPipeline(
        context = context,
        withAudio = true,
        withVideo = true,
        audioInputMode = audioInputMode,
        surfaceProcessorFactory = surfaceProcessorFactory,
        dispatcherProvider = dispatcherProvider
    ),
    dispatcherProvider = dispatcherProvider,
    audioSource = audioSource,
    videoSource = videoSource
), ISingleStreamer, IAudioSingleStreamer, IVideoSingleStreamer {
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

    override val audioConfigFlow: StateFlow<AudioConfig?> = pipelineOutput.audioCodecConfigFlow
    override val audioEncoder: IEncoder?
        get() = pipelineOutput.audioEncoder
    override val audioInput: IAudioInput = pipeline.audioInput

    override suspend fun setAudioSource(audioSourceFactory: IAudioSource.Factory) =
        afterInit { audioInput.setSource(audioSourceFactory) }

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

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun setAudioConfig(audioConfig: AudioConfig) =
        afterInit { pipelineOutput.setAudioCodecConfig(audioConfig) }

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

/**
 * Configures both video and audio settings.
 * It is the first method to call after a [SingleStreamer] instantiation.
 * It must be call when both stream and audio and video capture are not running.
 *
 * Use [IConfigurationInfo] to get value limits.
 *
 * If video encoder does not support [VideoConfig.level] or [VideoConfig.profile], it fallbacks
 * to video encoder default level and default profile.
 *
 * @param audioConfig Audio configuration to set
 * @param videoConfig Video configuration to set
 *
 * @throws [Throwable] if configuration can not be applied.
 * @see [SingleStreamer.release]
 */
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
suspend fun SingleStreamer.setConfig(audioConfig: AudioConfig, videoConfig: VideoConfig) {
    setAudioConfig(audioConfig)
    setVideoConfig(videoConfig)
}