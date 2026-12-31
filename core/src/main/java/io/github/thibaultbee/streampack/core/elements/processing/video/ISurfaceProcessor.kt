/*
 * Copyright (C) 2024 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.processing.video

import android.content.Context
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.interfaces.SuspendReleasable
import io.github.thibaultbee.streampack.core.elements.processing.video.outputs.ISurfaceOutput
import io.github.thibaultbee.streampack.core.elements.utils.av.video.DynamicRangeProfile
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

interface ISurfaceProcessor {
    /**
     * Mute the video stream.
     * The video stream will be replaced by a black screen.
     */
    var isMuted: Boolean

    /**
     * Factory interface for creating instances of [ISurfaceProcessor].
     */
    @SubclassOptInRequired(InternalStreamPackApi::class)
    interface Factory {
        /**
         * Creates a [ISurfaceProcessorInternal].
         *
         * Implementations must not block the calling thread (e.g. waiting for a GL context to be
         * ready). Defer such work to the processor thread: errors can be reported by the next
         * suspend call.
         */
        fun create(
            context: Context,
            dynamicRangeProfile: DynamicRangeProfile,
            dispatcherProvider: IVideoDispatcherProvider
        ): ISurfaceProcessorInternal
    }
}

/**
 * Interface for a surface processor that manages input and output surfaces.
 *
 * This interface allows for the creation, removal, and management of input and output surfaces
 * used in video processing.
 *
 * All functions suspend until the operation has been applied on the processor thread, and
 * rethrow any error that happened there.
 *
 * You can create your own implementation of this interface to handle custom effects or processing.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface ISurfaceProcessorInternal : ISurfaceProcessor, SuspendReleasable {
    /**
     * Creates a surface for a source to draw into.
     *
     * @param inputInfo describes the frames of the source. Every frame received on the returned
     * surface must be drawn with it.
     * @param timebase the timebase of the frame timestamps
     */
    suspend fun createInputSurface(inputInfo: SurfaceInputInfo, timebase: Timebase): Surface

    /**
     * Removes an input surface.
     *
     * The frames already queued in [surface] must be processed before it is removed.
     */
    suspend fun removeInputSurface(surface: Surface)

    suspend fun setTimebase(surface: Surface, timebase: Timebase)

    suspend fun addOutputSurface(surfaceOutput: ISurfaceOutput)

    suspend fun removeOutputSurface(surfaceOutput: ISurfaceOutput)

    suspend fun removeOutputSurface(surface: Surface)

    suspend fun removeAllOutputSurfaces()

    /**
     * Enables or disables drawing into an output surface.
     *
     * A disabled output surface stays registered (for example, it is still used to size a
     * snapshot) but no frame is drawn into it.
     *
     * Returns once the change has been applied on the processor thread: when [isEnabled] is
     * `false`, no draw into [surface] is in progress and none will start.
     */
    suspend fun setOutputSurfaceEnabled(surface: Surface, isEnabled: Boolean)
}
