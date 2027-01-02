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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.content.Context
import android.media.projection.MediaProjection
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSource
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSourceFactory
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_MEDIA_PROJECTION
import io.github.thibaultbee.streampack.core.pipelines.IAudioDispatcherProvider
import java.util.UUID

/**
 * A factory to create a [MediaProjectionAudioSource].
 *
 * If you want to share the [MediaProjection] to another source. You must use this factory.
 *
 * @param mediaProjection The media projection
 * @param effects The audio effects to apply
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class MediaProjectionAudioSourceFactory(
    private val mediaProjection: MediaProjection,
    effects: Set<UUID> = defaultAudioEffects
) : AudioRecordSourceFactory(effects) {
    override suspend fun createImpl(
        context: Context,
        dispatcherProvider: IAudioDispatcherProvider
    ): AudioRecordSource {
        return MediaProjectionAudioSource(
            mediaProjection,
            dispatcherProvider.createAudioHandlerExecutor(THREAD_NAME_MEDIA_PROJECTION)
        )
    }

    override fun isSourceEquals(source: IAudioSourceInternal?): Boolean {
        return source is MediaProjectionAudioSource && source.mediaProjection == mediaProjection
    }

    override fun toString(): String {
        return "MediaProjectionAudioSourceFactory(mediaProjection=$mediaProjection, effects=$effects)"
    }
}
