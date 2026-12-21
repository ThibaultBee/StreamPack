/*
 * Copyright (C) 2022 Thibault B.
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
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.MediaDescriptor
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoder
import io.github.thibaultbee.streampack.core.elements.endpoints.DynamicEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.sources.AudioSources
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.pipelines.AudioInputMode
import io.github.thibaultbee.streampack.core.pipelines.AudioInputMode.CALLBACK
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.createEncodingOutput
import io.github.thibaultbee.streampack.core.streamers.AbstractStreamer
import io.github.thibaultbee.streampack.core.streamers.infos.IConfigurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.configurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.infoOrFrom
import io.github.thibaultbee.streampack.core.streamers.utils.mergeThrowableFlows
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.StateFlow

/**
 * A [ISingleStreamer] implementation for audio only (without video).
 *
 * Give its initial source to the constructor (for example, `audioSource =
 * AudioSources.microphone()`) or set it later. The constructor doesn't wait for the initial source:
 * it returns at once and sets it in the background. The streamer's own methods wait for it, so a
 * source set later is never replaced by an initial one. Call [awaitInitialized] before reading
 * [audioInput] directly. A failure to set an initial source is reported in [throwableFlow]: the
 * streamer stays usable, set another source to recover.
 *
 * @param context the application context
 * @param audioSource the initial audio source (see [AudioSources]), or null to set it later
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 */
@OptIn(InternalStreamPackApi::class)
class AudioOnlySingleStreamer(
    context: Context,
    audioSource: IAudioSource.Factory? = null,
    audioInputMode: AudioInputMode = CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider()
) : AbstractStreamer(
    pipeline = StreamerPipeline(
        context = context,
        withAudio = true,
        withVideo = false,
        audioInputMode = audioInputMode,
        dispatcherProvider = dispatcherProvider
    ),
    dispatcherProvider = dispatcherProvider,
    audioSource = audioSource,
    videoSource = null
), ISingleStreamer, IAudioSingleStreamer {
    private val pipelineOutput = pipeline.createEncodingOutput(
        endpointFactory = endpointFactory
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
        get() = configurationInfo(endpoint.info)

    override val audioConfigFlow: StateFlow<AudioConfig?> = pipelineOutput.audioCodecConfigFlow
    override val audioEncoder: IEncoder?
        get() = pipelineOutput.audioEncoder
    override val audioInput: IAudioInput = pipeline.audioInput

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun setAudioConfig(audioConfig: AudioConfig) =
        afterInit { pipelineOutput.setAudioCodecConfig(audioConfig) }

    override suspend fun setAudioSource(audioSourceFactory: IAudioSource.Factory) =
        afterInit { pipeline.setAudioSource(audioSourceFactory) }

    override fun getInfo(descriptor: MediaDescriptor) =
        configurationInfo(endpoint.infoOrFrom(descriptor))

    override suspend fun open(descriptor: MediaDescriptor) =
        afterInit { pipelineOutput.open(descriptor) }

    override suspend fun close() = pipelineOutput.close()

    override suspend fun startStream() = afterInit { pipelineOutput.startStream() }

    override suspend fun startStream(descriptor: MediaDescriptor) =
        afterInit { pipelineOutput.startStream(descriptor) }

    init {
        startInit() // Last: every property is set before the initial sources are
    }
}