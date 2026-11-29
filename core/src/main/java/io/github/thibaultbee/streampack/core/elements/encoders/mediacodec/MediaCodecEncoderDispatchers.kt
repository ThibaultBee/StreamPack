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
package io.github.thibaultbee.streampack.core.elements.encoders.mediacodec

import android.media.MediaCodec
import io.github.thibaultbee.streampack.core.elements.utils.extensions.close
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_ENCODER_INPUT_PREFIX
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_ENCODER_PREFIX
import io.github.thibaultbee.streampack.core.pipelines.IAudioDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher

/**
 * The threads used by a [MediaCodecEncoder].
 *
 * It is meant to be reused across encoder sessions: [MediaCodecEncoder] uses it but never
 * releases it. The owner calls [release] once no encoder uses it anymore.
 *
 * Each thread is only created on first use:
 * - [inputDispatcher]: processes [MediaCodec.Callback.onInputBufferAvailable] (async mode only).
 * - [outputDispatcher]: processes [MediaCodec.Callback.onOutputBufferAvailable] and sync mode.
 */
internal class MediaCodecEncoderDispatchers(
    inputDispatcherFactory: () -> CoroutineDispatcher,
    outputDispatcherFactory: () -> CoroutineDispatcher
) {
    private val lazyInputDispatcher = lazy(inputDispatcherFactory)
    private val lazyOutputDispatcher = lazy(outputDispatcherFactory)

    val inputDispatcher: CoroutineDispatcher
        get() = lazyInputDispatcher.value

    val outputDispatcher: CoroutineDispatcher
        get() = lazyOutputDispatcher.value

    /**
     * Releases the created threads.
     */
    fun release() {
        if (lazyInputDispatcher.isInitialized()) {
            lazyInputDispatcher.value.close()
        }
        if (lazyOutputDispatcher.isInitialized()) {
            lazyOutputDispatcher.value.close()
        }
    }

    companion object {
        /**
         * Creates [MediaCodecEncoderDispatchers] for an audio encoder.
         */
        fun createAudio(dispatcherProvider: IAudioDispatcherProvider) =
            MediaCodecEncoderDispatchers(
                inputDispatcherFactory = {
                    dispatcherProvider.createAudioDispatcher(1, THREAD_NAME_ENCODER_INPUT_PREFIX)
                },
                outputDispatcherFactory = {
                    dispatcherProvider.createAudioDispatcher(1, THREAD_NAME_ENCODER_PREFIX)
                }
            )

        /**
         * Creates [MediaCodecEncoderDispatchers] for a video encoder.
         */
        fun createVideo(dispatcherProvider: IVideoDispatcherProvider) =
            MediaCodecEncoderDispatchers(
                inputDispatcherFactory = {
                    dispatcherProvider.createVideoDispatcher(1, THREAD_NAME_ENCODER_INPUT_PREFIX)
                },
                outputDispatcherFactory = {
                    dispatcherProvider.createVideoDispatcher(1, THREAD_NAME_ENCODER_PREFIX)
                }
            )
    }
}
