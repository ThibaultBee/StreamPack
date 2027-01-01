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
package io.github.thibaultbee.streampack.core.pipelines.outputs

import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.data.RawFrame
import io.github.thibaultbee.streampack.core.elements.encoders.IEncoderInternal.IAsyncByteBufferInput.OnFrameRequestedListener
import io.github.thibaultbee.streampack.core.elements.sources.audio.AudioSourceConfig
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

/**
 * The link between a pipeline and one of its outputs.
 *
 * The pipeline creates the connection and passes it to the output constructor (see
 * [IPipelineOutputInternal.Factory]). The output calls it when its own state changes. Every call
 * returns once the pipeline has applied the change.
 *
 * Rules for an output:
 * - Do not call the connection from the constructor: the output is registered once the
 * constructor has returned.
 * - Call [close] when the output is released.
 * - The pipeline never holds a lock while it calls an output, so the output may call the
 * connection while holding its own lock.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IPipelineConnection {
    /**
     * The audio consumer, or `null` if the pipeline has no audio.
     */
    val audio: IAudioPipelineConsumer?

    /**
     * The video consumer, or `null` if the pipeline has no video.
     */
    val video: IVideoPipelineConsumer?

    /**
     * Disconnects the output from the pipeline.
     *
     * It removes the output surface, stops consuming audio and video, removes the output source
     * configurations and unregisters the output. It returns once done.
     *
     * It is idempotent. After it, calls that add or start something throw and the others are
     * ignored.
     */
    suspend fun close()
}

/**
 * Receives the audio frames of the pipeline, in push mode.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IAudioFrameSink {
    /**
     * Receives an audio frame. The sink owns the frame and must close it.
     *
     * It is called on the audio input thread, and [ISyncAudioPipelineConsumer.stop] waits for it to
     * return. It must not wait for anything that is waiting for [ISyncAudioPipelineConsumer.stop],
     * such as a lock held by the output while it stops.
     */
    suspend fun queueAudioFrame(frame: RawFrame)
}

/**
 * The audio side of an [IPipelineConnection].
 *
 * It is either an [ISyncAudioPipelineConsumer] (the pipeline pushes the audio frames to the output)
 * or an [IAsyncAudioPipelineConsumer] (the output pulls the audio frames), depending on the audio
 * input mode of the pipeline.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IAudioPipelineConsumer {
    /**
     * Sets the audio source configuration this output needs.
     *
     * The pipeline merges it with the configurations of the other outputs and applies the
     * result to the audio input. The configuration of the audio input can't change while it
     * streams.
     *
     * @param config the configuration
     * @throws Throwable if the configuration is not compatible with the other outputs', or if
     * it would change the configuration of the audio input while it streams
     */
    suspend fun setSourceConfig(config: AudioSourceConfig)

    /**
     * Removes the audio source configuration of this output: it doesn't constrain the other outputs
     * anymore. It does nothing if there is none.
     */
    suspend fun invalidateSourceConfig()

    /**
     * Stops consuming audio. It stops the audio input if this output was the last audio consumer.
     *
     * It is idempotent.
     */
    suspend fun stop()
}

/**
 * An audio consumer where the pipeline pushes the audio frames to the output.
 *
 * Several outputs can consume audio at the same time: each one receives its own copy of the
 * frames.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface ISyncAudioPipelineConsumer : IAudioPipelineConsumer {
    /**
     * Starts consuming audio: the audio frames are delivered to [sink]. It starts the audio input
     * if this output is the first audio consumer.
     *
     * Frames are only delivered once the audio input has a configuration: an output that runs
     * alone (such as a VU meter outside a stream) must call [setSourceConfig] first.
     *
     * @throws Throwable if there is no audio source or if this output's configuration is not
     * compatible with the audio input
     */
    suspend fun start(sink: IAudioFrameSink)

    /**
     * Stops consuming audio. It stops the audio input if this output was the last audio consumer.
     *
     * It returns once no frame can reach the sink anymore. It is idempotent.
     */
    override suspend fun stop()
}

/**
 * An audio consumer where the output pulls the audio frames, with [frameRequestedListener].
 *
 * Only one output can have it: creating a second output that consumes audio throws.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IAsyncAudioPipelineConsumer : IAudioPipelineConsumer {
    /**
     * The listener an audio encoder pulls the audio frames from.
     */
    val frameRequestedListener: OnFrameRequestedListener

    /**
     * Starts consuming audio. It starts the audio input if needed.
     *
     * @throws Throwable if there is no audio source, or if this output's configuration is not
     * compatible with the audio input
     */
    suspend fun start()
}

/**
 * The video side of an [IPipelineConnection].
 *
 * An output has at most one surface. A registered surface is not drawn into until it is enabled
 * with [setSurfaceEnabled].
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IVideoPipelineConsumer {
    /**
     * Sets the video source configuration this output needs.
     *
     * The pipeline merges it with the configurations of the other outputs and applies the
     * result to the video input. While it streams, the video input only changes if an output needs
     * a larger resolution: the frames are always scaled to the surface of each output, so the
     * running outputs don't change, but their video may freeze shortly. Otherwise, it stays as it
     * is, even if its resolution is larger than needed.
     *
     * @param config the configuration
     * @throws Throwable if the configuration is not compatible with the other outputs' (they must
     * have the same fps and dynamic range), or if the video source can't apply it
     */
    suspend fun setSourceConfig(config: VideoSourceConfig)

    /**
     * Removes the video source configuration of this output: it doesn't constrain the other outputs
     * anymore. It does nothing if there is none.
     */
    suspend fun invalidateSourceConfig()

    /**
     * Registers the output surface, disabled.
     *
     * The pipeline draws into it with the size and rotation of [descriptor]. To change them,
     * remove the surface and add it again with a new descriptor.
     *
     * @throws Throwable if another surface is registered: remove it first
     */
    suspend fun addSurface(descriptor: SurfaceDescriptor)

    /**
     * Unregisters the output surface.
     *
     * It returns once the pipeline will never draw into [surface] again: the surface, and the
     * codec behind it, can then be released or reset. It is ignored if [surface] is not
     * registered.
     */
    suspend fun removeSurface(surface: Surface)

    /**
     * Enables or disables drawing into the registered surface.
     *
     * It returns once applied. When [isEnabled] is `false`, no draw into [surface] is in progress
     * and none will start: the codec behind it can be flushed.
     */
    suspend fun setSurfaceEnabled(surface: Surface, isEnabled: Boolean)

    /**
     * Starts consuming video. It starts the video input if this output is the first video
     * consumer.
     *
     * @throws Throwable if there is no video source or if this output's configuration is not
     * compatible with the video input
     */
    suspend fun start()

    /**
     * Stops consuming video. It stops the video input if this output was the last video
     * consumer. It is idempotent.
     */
    suspend fun stop()
}
