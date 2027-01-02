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
package io.github.thibaultbee.streampack.core.elements.sources.audiorecord

import android.content.Context
import android.media.audiofx.AudioEffect
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSource.Companion.isEffectAvailable
import io.github.thibaultbee.streampack.core.pipelines.IAudioDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import java.util.UUID

@OptIn(InternalStreamPackApi::class)
internal abstract class AudioRecordSourceFactory(
    protected val effects: Set<UUID>
) : IAudioSource.Factory {
    /**
     * Create an [AudioRecordSource] implementation.
     */
    internal abstract suspend fun createImpl(
        context: Context,
        dispatcherProvider: IAudioDispatcherProvider
    ): AudioRecordSource

    override suspend fun create(
        context: Context,
        dispatcherProvider: IAudioDispatcherProvider
    ): IAudioSourceInternal {
        return createImpl(context, dispatcherProvider).apply {
            effects.forEach { effect ->
                if (isEffectAvailable(effect)) {
                    addEffect(effect)
                }
            }
        }
    }

    companion object {
        internal val defaultAudioEffects = setOf(
            AudioEffect.EFFECT_TYPE_AEC,
            AudioEffect.EFFECT_TYPE_NS
        )
    }
}
