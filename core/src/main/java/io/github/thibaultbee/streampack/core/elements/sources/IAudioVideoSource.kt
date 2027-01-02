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
package io.github.thibaultbee.streampack.core.elements.sources

import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource

/**
 * The public interface for sources that produce both audio and video from a single origin
 * (a [android.media.projection.MediaProjection], a media player,...).
 *
 * Audio and video are still handled by independent inputs in StreamPack: an
 * [IAudioVideoSource.Factory] is only a pair of linked [IAudioSource.Factory] and
 * [IVideoSource.Factory] that share the same origin.
 */
interface IAudioVideoSource {
    /**
     * A factory that provides linked audio and video source factories.
     *
     * Implementations must return the same factory instances on every access: they are used
     * to detect whether the current sources already come from this origin (see
     * [IAudioSource.Factory.isSourceEquals] and [IVideoSource.Factory.isSourceEquals]).
     *
     * Both halves can also be used separately, for example with an audio-only or a video-only
     * streamer.
     */
    interface Factory {
        /**
         * The factory of the audio half.
         */
        val audioSourceFactory: IAudioSource.Factory

        /**
         * The factory of the video half.
         */
        val videoSourceFactory: IVideoSource.Factory
    }
}
