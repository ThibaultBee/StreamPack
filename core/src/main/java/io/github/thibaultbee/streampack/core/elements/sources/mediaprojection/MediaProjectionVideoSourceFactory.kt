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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.content.Context
import android.media.projection.MediaProjection
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_MEDIA_PROJECTION
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

/**
 * A factory to create a [MediaProjectionVideoSource].
 *
 * @param mediaProjection The media projection
 * @param overrideRotation The override rotation. If null, the rotation is taken from the device orientation. Use this to force a specific rotation of the media projection surface.
 */
@OptIn(InternalStreamPackApi::class)
internal class MediaProjectionVideoSourceFactory(
    private val mediaProjection: MediaProjection,
    @RotationValue private val overrideRotation: Int? = null
) :
    IVideoSource.Factory {
    override suspend fun create(
        context: Context,
        dispatcherProvider: IVideoDispatcherProvider
    ): IVideoSourceInternal {
        val source = MediaProjectionVideoSource(
            context,
            mediaProjection,
            dispatcherProvider.createVideoHandlerExecutor(THREAD_NAME_MEDIA_PROJECTION),
            overrideRotation
        )
        return source
    }

    override fun isSourceEquals(source: IVideoSourceInternal?): Boolean {
        return source is MediaProjectionVideoSource && source.mediaProjection == mediaProjection
    }

    override fun toString(): String {
        return "MediaProjectionVideoSourceFactory(mediaProjection=$mediaProjection, overrideRotation=$overrideRotation)"
    }
}
