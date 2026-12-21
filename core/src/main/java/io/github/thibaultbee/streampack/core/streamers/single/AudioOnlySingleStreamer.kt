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
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.pipelines.AudioInputMode
import io.github.thibaultbee.streampack.core.pipelines.AudioInputMode.CALLBACK
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
import io.github.thibaultbee.streampack.core.pipelines.outputs.encoding.createEncodingOutput
import io.github.thibaultbee.streampack.core.streamers.infos.IConfigurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.StreamerInitializer
import io.github.thibaultbee.streampack.core.streamers.utils.configurationInfo
import io.github.thibaultbee.streampack.core.streamers.utils.infoOrFrom
import io.github.thibaultbee.streampack.core.streamers.utils.mergeThrowableFlows
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow

/**
 * A [ISingleStreamer] implementation for audio only (without video).
 *
 * Set its source in [onInit], for example with `setMicrophoneSource()`. The constructor doesn't
 * wait for [onInit]: it returns at once and [onInit] runs in the background. The streamer's own
 * methods wait for it (except when called from [onInit] itself), so a source set later is never
 * replaced by [onInit]. Call [awaitInitialized] before reading [audioInput] directly. A failure in
 * [onInit] is reported in [throwableFlow]: the streamer stays usable, set another source to
 * recover.
 *
 * @param context the application context
 * @param audioInputMode the audio output mode. By default, it is [AudioInputMode.CALLBACK].
 * @param endpointFactory the [IEndpoint.Factory] implementation. By default, it is a [DynamicEndpointFactory].
 * @param dispatcherProvider the [IDispatcherProvider] implementation. By default, it is a [DispatcherProvider].
 * @param onInit the block that sets the source, run in the background with the streamer as
 *     receiver. Don't call [release] from it.
 */
@OptIn(InternalStreamPackApi::class)
class AudioOnlySingleStreamer(
    context: Context,
    audioInputMode: AudioInputMode = CALLBACK,
    endpointFactory: IEndpoint.Factory = DynamicEndpointFactory(),
    dispatcherProvider: IDispatcherProvider = DispatcherProvider(),
    onInit: (suspend AudioOnlySingleStreamer.() -> Unit)? = null
) : ISingleStreamer, IAudioSingleStreamer {
    private val coroutineScope = CoroutineScope(dispatcherProvider.default)

    private val pipeline = StreamerPipeline(
        context = context,
        withAudio = true,
        withVideo = false,
        audioInputMode = audioInputMode,
        dispatcherProvider = dispatcherProvider
    )
    private val pipelineOutput = pipeline.createEncodingOutput(
        endpointFactory = endpointFactory
    )
    private val initializer =
        StreamerInitializer(coroutineScope) { onInit?.invoke(this@AudioOnlySingleStreamer) }

    override val throwableFlow: StateFlow<Throwable?> =
        mergeThrowableFlows(
            coroutineScope,
            initializer.throwableFlow,
            pipeline.throwableFlow,
            pipelineOutput.throwableFlow
        )
    override val isOpenFlow: StateFlow<Boolean> = pipelineOutput.isOpenFlow
    override val isStreamingFlow: StateFlow<Boolean> = pipeline.isStreamingFlow

    override val endpoint: IEndpoint
        get() = pipelineOutput.endpoint
    override val info: IConfigurationInfo
        get() = configurationInfo(endpoint.info)

    override val audioConfigFlow: StateFlow<AudioConfig?> = pipelineOutput.audioCodecConfigFlow
    override val audioEncoder: IEncoder?
        get() = pipelineOutput.audioEncoder
    override val audioInput: IAudioInput = pipeline.audioInput

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun setAudioConfig(audioConfig: AudioConfig) {
        awaitInitialized()
        pipelineOutput.setAudioCodecConfig(audioConfig)
    }

    override suspend fun setAudioSource(audioSourceFactory: IAudioSource.Factory) {
        awaitInitialized() // The source set at creation must not replace this one
        pipeline.setAudioSource(audioSourceFactory)
    }

    override fun getInfo(descriptor: MediaDescriptor) =
        configurationInfo(endpoint.infoOrFrom(descriptor))

    override suspend fun open(descriptor: MediaDescriptor) {
        awaitInitialized()
        pipelineOutput.open(descriptor)
    }

    override suspend fun close() = pipelineOutput.close()

    override suspend fun startStream() {
        awaitInitialized()
        pipelineOutput.startStream()
    }

    override suspend fun startStream(descriptor: MediaDescriptor) {
        awaitInitialized()
        pipelineOutput.startStream(descriptor)
    }

    override suspend fun stopStream() = pipeline.stopStream()

    override suspend fun release() {
        initializer.cancelAndJoin() // No source is set after the pipeline is released
        pipeline.release()
        coroutineScope.cancel()
    }

    override suspend fun awaitInitialized() = initializer.await()

    init {
        initializer.start() // Last: every property is set before onInit runs
    }
}