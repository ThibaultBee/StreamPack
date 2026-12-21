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
package io.github.thibaultbee.streampack.core.streamers

import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.interfaces.IStreamer
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.StreamerPipeline
import io.github.thibaultbee.streampack.core.streamers.utils.StreamerInitializer
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow

/**
 * Base of the streamers: it owns the [StreamerPipeline] and sets the streamer's initial sources.
 *
 * The initial sources are set in the background: creating a streamer doesn't suspend. The
 * streamer's methods that use the sources or start the stream wait for them with [afterInit], so
 * that a source set later is never replaced by an initial one.
 *
 * Only the streamers of this library extend it.
 *
 * @param pipeline the streamer's pipeline
 * @param dispatcherProvider the [IDispatcherProvider] implementation
 * @param audioSource the initial audio source, or null for none
 * @param videoSource the initial video source, or null for none
 */
@OptIn(InternalStreamPackApi::class)
abstract class AbstractStreamer internal constructor(
    internal val pipeline: StreamerPipeline,
    dispatcherProvider: IDispatcherProvider,
    audioSource: IAudioSource.Factory?,
    videoSource: IVideoSource.Factory?
) : IStreamer {
    internal val coroutineScope = CoroutineScope(dispatcherProvider.default)

    internal val initializer = StreamerInitializer(coroutineScope) {
        setInitialSources(audioSource, videoSource)
    }

    override val isStreamingFlow: StateFlow<Boolean> = pipeline.isStreamingFlow

    override suspend fun stopStream() = pipeline.stopStream()

    override suspend fun release() {
        initializer.cancelAndJoin() // No source is set after the pipeline is released
        pipeline.release()
        coroutineScope.cancel()
    }

    override suspend fun awaitInitialized() = initializer.await()

    /**
     * Runs [block] once the initial sources are set (or failed to be set).
     */
    internal suspend inline fun <T> afterInit(block: () -> T): T {
        awaitInitialized()
        return block()
    }

    /**
     * Starts setting the initial sources. A streamer calls it at the very end of its constructor,
     * so that every property is set first.
     */
    internal fun startInit() = initializer.start()

    /**
     * Sets each source on its own: the audio source is set even if the video source fails. The
     * first failure is thrown, with the other one suppressed.
     */
    private suspend fun setInitialSources(
        audioSource: IAudioSource.Factory?,
        videoSource: IVideoSource.Factory?
    ) {
        var failure: Throwable? = null
        suspend fun attempt(block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                failure?.addSuppressed(t) ?: run { failure = t }
            }
        }
        videoSource?.let { attempt { pipeline.videoInput.setSource(it) } }
        audioSource?.let { attempt { pipeline.audioInput.setSource(it) } }
        failure?.let { throw it }
    }
}
