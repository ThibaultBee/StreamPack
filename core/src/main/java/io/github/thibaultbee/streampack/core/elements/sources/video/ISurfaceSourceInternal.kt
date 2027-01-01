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
package io.github.thibaultbee.streampack.core.elements.sources.video

import android.util.Size
import android.view.Surface
import io.github.thibaultbee.streampack.core.elements.utils.time.Timebase
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

/**
 * Interface for video source that provides a [Surface] for video stream.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface ISurfaceSourceInternal {
    /**
     * Gets the timebase used for the video source.
     * If you can, prefer [Timebase.REALTIME] for video sources.
     */
    val timebase: Timebase

    /**
     * Gets the output surface for the video stream.
     *
     * @return The [Surface] used for video capture
     */
    suspend fun getOutput(): Surface?

    /**
     * Sets the output surface for the video stream.
     *
     * It is called by the [ISurfaceSourceInternal] user.
     *
     * @param surface The [Surface] used for video capture
     */
    suspend fun setOutput(surface: Surface)

    /**
     * Resets the output surface for the video stream.
     *
     * When the output is reset, the [ISurfaceSourceInternal] should stop sending frames to the surface set
     * by [setOutput]. The implementation must forget the previous surface.
     * [getOutput] should return null until a new surface is set.
     */
    suspend fun resetOutput()
}

/**
 * A surface source whose orientation, mirroring or frame size can change while it streams. For
 * example, a screen that rotates.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IReplaceableSurfaceSourceInternal : ISurfaceSourceInternal {
    /**
     * To call when the source changes.
     *
     * It is set by the [ISurfaceSourceInternal] user, before the first [setOutput].
     */
    var outputReplacer: ISurfaceOutputReplacer?
}

/**
 * A surface source whose resolution can change while it streams. For example, when an output with a
 * larger resolution is configured during a stream.
 *
 * Without it, such a change is refused while the source streams. A source with its own size (see
 * [ISourceInfoProvider.getSurfaceSize]) doesn't need it.
 */
@SubclassOptInRequired(InternalStreamPackApi::class)
interface IResizableSurfaceSourceInternal : ISurfaceSourceInternal {
    /**
     * Changes the resolution and moves to [surface], without stopping the stream.
     *
     * It is only called while the source streams. Once it returns, [getOutput] must return
     * [surface] and the source must not draw into the previous surface anymore: it is about to be
     * released.
     *
     * If it throws, [getOutput] must return the previous surface, and the source must still stream
     * into it. If this is not possible, [IVideoSourceInternal.stateFlow] must not be streaming
     * anymore: the input then stops.
     *
     * @param resolution the new [VideoSourceConfig.resolution]. The rest of the configuration
     * doesn't change.
     * @param surface the surface to stream into, created for [resolution]
     */
    suspend fun resize(resolution: Size, surface: Surface)
}

/**
 * Replaces the output surface of a source that changes while it streams.
 */
fun interface ISurfaceOutputReplacer {
    /**
     * Replaces the output surface by a new one, created for [infoProvider].
     *
     * The frames of the previous surface keep the previous info, and the frames of the new surface
     * are drawn with the new one: no frame is drawn with the wrong size or orientation.
     *
     * It waits for the operations in progress on the source (start, stop, configure, release…). So
     * the source must not call it from its own functions, nor with a lock that they need.
     *
     * It is ignored, without calling [switchOutput], if the source is not used anymore or if it has
     * no output.
     *
     * @param infoProvider the new info. Its values must not change afterwards.
     * @param switchOutput moves the source to the new surface. `surfaceSize` is the size of this
     * surface: [ISourceInfoProvider.getSurfaceSize] for the current resolution. Once it returns, the source must not
     * draw into the previous surface, [ISurfaceSourceInternal.getOutput] must return the new
     * surface and [IVideoSourceInternal.infoProvider] the new info. If it throws, the source must
     * still use the previous surface.
     */
    suspend fun replaceOutput(
        infoProvider: ISourceInfoProvider,
        switchOutput: suspend (newSurface: Surface, surfaceSize: Size) -> Unit
    )
}
