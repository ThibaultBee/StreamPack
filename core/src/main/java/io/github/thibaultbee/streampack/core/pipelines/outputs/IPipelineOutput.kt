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
package io.github.thibaultbee.streampack.core.pipelines.outputs

import android.content.Context
import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.interfaces.IStreamer
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * An output component for a streamer.
 */
interface IPipelineOutput : IStreamer {
    /**
     * Whether the output has audio.
     */
    val withAudio: Boolean

    /**
     * Whether the output has video.
     */
    val withVideo: Boolean
}

/**
 * Whether the output is streaming.
 */
val IPipelineOutput.isStreaming: Boolean
    get() = isStreamingFlow.value

/**
 * Clean and reset the output synchronously.
 *
 * @see [IPipelineOutput.release]
 */
fun IPipelineOutput.releaseBlocking(dispatcher: CoroutineDispatcher = Dispatchers.Default) =
    runBlocking(dispatcher) {
        release()
    }

/**
 * An output created by a pipeline.
 *
 * The pipeline creates it with a [Factory] and passes an [IPipelineConnection] to it. The output
 * uses the connection to consume audio and video and to set its source configurations.
 *
 * [release] must call [IPipelineConnection.close]: releasing the output removes it from the
 * pipeline.
 */
@InternalStreamPackApi
interface IPipelineOutputInternal : IPipelineOutput {
    /**
     * Creates an output connected to a pipeline.
     */
    fun interface Factory<T : IPipelineOutputInternal> {
        /**
         * Creates the output.
         *
         * The output must not call [connection] from its constructor.
         *
         * @param connection the connection to the pipeline
         * @param context the application context of the pipeline
         * @param dispatcherProvider the dispatcher provider of the pipeline
         */
        fun create(
            connection: IPipelineConnection,
            context: Context,
            dispatcherProvider: IDispatcherProvider
        ): T
    }
}

/**
 * A [Surface] with its resolution.
 *
 * @param surface The [Surface].
 * @param resolution The resolution of the [Surface].
 * @param targetRotation The target rotation in [Surface] rotation ([Surface.ROTATION_0], ...).
 * @param isEncoderInputSurface Whether the [Surface] is used as an input for a video encoder.
 */
data class SurfaceDescriptor(
    val surface: Surface,
    val resolution: Size,
    @RotationValue val targetRotation: Int = 0,
    val isEncoderInputSurface: Boolean = false
)
