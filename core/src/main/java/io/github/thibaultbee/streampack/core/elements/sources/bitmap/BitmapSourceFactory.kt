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
package io.github.thibaultbee.streampack.core.elements.sources.bitmap

import android.content.Context
import android.graphics.Bitmap
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.pipelines.IVideoDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi

/**
 * A factory to create a [BitmapSource].
 *
 * @param bitmap the [Bitmap] to stream.
 */
@OptIn(InternalStreamPackApi::class)
internal class BitmapSourceFactory(private val bitmap: Bitmap) : IVideoSource.Factory {
    override suspend fun create(
        context: Context,
        dispatcherProvider: IVideoDispatcherProvider
    ): IVideoSourceInternal {
        return BitmapSource(bitmap, dispatcherProvider.io)
    }

    override fun isSourceEquals(source: IVideoSourceInternal?): Boolean {
        return source is BitmapSource && source.bitmap == bitmap
    }

    override fun toString(): String {
        return "BitmapSourceFactory(bitmap=$bitmap)"
    }
}
