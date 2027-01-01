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
package io.github.thibaultbee.streampack.core.pipelines

import android.content.Context
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.processing.video.ISurfaceProcessor
import io.github.thibaultbee.streampack.core.elements.sources.video.VideoSourceConfig
import io.github.thibaultbee.streampack.core.elements.utils.extensions.isCompatibleWith
import io.github.thibaultbee.streampack.core.elements.utils.extensions.update
import io.github.thibaultbee.streampack.core.logger.Logger
import io.github.thibaultbee.streampack.core.pipelines.inputs.VideoInput
import io.github.thibaultbee.streampack.core.pipelines.inputs.VideoOutputSurface
import io.github.thibaultbee.streampack.core.pipelines.outputs.IVideoPipelineConsumer
import io.github.thibaultbee.streampack.core.pipelines.outputs.SurfaceDescriptor
import io.github.thibaultbee.streampack.core.pipelines.utils.SourceConfigUtils
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import java.util.concurrent.atomic.AtomicReference

/**
 * The video input and its consumers: the video consumers of the outputs, and their surfaces.
 *
 * @param isMirroringRequired whether the output surfaces must be mirrored
 * @param onInputRunningChanged see [InputConsumers]
 */
@OptIn(InternalStreamPackApi::class)
internal class VideoConsumers(
    context: Context,
    surfaceProcessorFactory: ISurfaceProcessor.Factory,
    dispatcherProvider: IDispatcherProvider,
    private val isMirroringRequired: () -> Boolean,
    onInputRunningChanged: (isRunning: Boolean) -> Unit
) {
    val input = VideoInput(context, surfaceProcessorFactory, dispatcherProvider) {
        outputSurfaces()
    }

    private val consumers = InputConsumers(
        object : InputConsumers.Input<VideoSourceConfig> {
            override val name = "video"
            override val hasSource
                get() = input.sourceFlow.value != null
            override val sourceConfig
                get() = input.sourceConfigFlow.value

            override fun merge(configs: Collection<VideoSourceConfig>) =
                SourceConfigUtils.buildVideoSourceConfig(configs.toSet())

            override fun isCompatible(config: VideoSourceConfig, inputConfig: VideoSourceConfig) =
                config.isCompatibleWith(inputConfig)

            override suspend fun setSourceConfig(config: VideoSourceConfig) =
                input.setSourceConfig(config)

            override suspend fun start() = input.startStream()
            override suspend fun stop() = input.stopStream()
        },
        dispatcherProvider.default,
        onInputRunningChanged
    )

    /**
     * The registered surface of each consumer, in registration order. Published for [outputSurfaces].
     */
    private val surfaces = AtomicReference<Map<VideoConsumer, RegisteredSurface>>(emptyMap())

    /**
     * The registered output surfaces, for the video input to (re)build its outputs.
     */
    private fun outputSurfaces(): List<VideoOutputSurface> {
        val isMirroringRequired = isMirroringRequired()
        return surfaces.get().values.map {
            VideoOutputSurface(it.descriptor, isMirroringRequired, it.isEnabled)
        }
    }

    /**
     * Creates the video consumer of an output.
     */
    fun createConsumer() = VideoConsumer().also { consumers.register(it) }

    /**
     * The video consumer of an output. An output has at most one surface.
     */
    inner class VideoConsumer : IVideoPipelineConsumer {
        private val registeredSurface: RegisteredSurface?
            get() = surfaces.get()[this]

        override suspend fun setSourceConfig(config: VideoSourceConfig) =
            consumers.setSourceConfig(this, config)

        override suspend fun invalidateSourceConfig() = consumers.invalidateSourceConfig(this)

        override suspend fun start() = consumers.start(this)

        override suspend fun stop() = consumers.stop(this)

        override suspend fun addSurface(descriptor: SurfaceDescriptor) {
            consumers.checkIsRegistered(this)
            val registered = registeredSurface
            require((registered == null) || (registered.descriptor.surface == descriptor.surface)) {
                "Another surface is registered: remove it first"
            }
            surfaces.update { it + (this to RegisteredSurface(descriptor, isEnabled = false)) }
            input.addOutputSurface(
                VideoOutputSurface(descriptor, isMirroringRequired(), isEnabled = false)
            )
        }

        override suspend fun removeSurface(surface: Surface) {
            if (registeredSurface?.descriptor?.surface != surface) {
                return
            }
            surfaces.update { it - this }
            // Returns once the processor will never draw into the surface again
            input.removeOutputSurface(surface)
        }

        override suspend fun setSurfaceEnabled(surface: Surface, isEnabled: Boolean) {
            val registered = registeredSurface
            if ((registered == null) || (registered.descriptor.surface != surface)) {
                check(!isEnabled) { "Surface is not registered" }
                return
            }
            if (isEnabled) {
                consumers.checkIsRegistered(this)
            }
            surfaces.update { it + (this to registered.copy(isEnabled = isEnabled)) }
            // Returns once the processor has applied it
            input.setOutputSurfaceEnabled(surface, isEnabled)
        }

        /**
         * Removes the surface, stops consuming and forgets this consumer: its connection is closed.
         */
        suspend fun close() {
            registeredSurface?.let {
                try {
                    removeSurface(it.descriptor.surface)
                } catch (t: Throwable) {
                    Logger.w(TAG, "close: Can't remove the surface: ${t.message}")
                }
            }
            consumers.unregister(this)
        }
    }

    private data class RegisteredSurface(val descriptor: SurfaceDescriptor, val isEnabled: Boolean)

    private companion object {
        private const val TAG = "VideoConsumers"
    }
}
