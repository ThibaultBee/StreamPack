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
package io.github.thibaultbee.streampack.core.interfaces

import io.github.thibaultbee.streampack.core.elements.sources.AudioSources
import io.github.thibaultbee.streampack.core.elements.sources.VideoSources
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput

/**
 * An audio single Streamer
 */
interface IWithAudioSource {
    /**
     * The audio input to access to advanced settings.
     */
    val audioInput: IAudioInput

    /**
     * Sets a new audio source.
     *
     * For the built-in sources, see [AudioSources] (for example,
     * `setAudioSource(AudioSources.microphone())`). For your own source, implement
     * [IAudioSource.Factory].
     *
     * @param audioSourceFactory The new audio source factory.
     */
    suspend fun setAudioSource(audioSourceFactory: IAudioSource.Factory) {
        audioInput.setSource(audioSourceFactory)
    }
}

/**
 * A video single streamer.
 */
interface IWithVideoSource {
    /**
     * The video input to access to advanced settings.
     */
    val videoInput: IVideoInput

    /**
     * Sets the video source.
     *
     * The previous video source will be released unless its preview is still running.
     *
     * For the built-in sources, see [VideoSources] (for example,
     * `setVideoSource(VideoSources.camera(cameraId))`). For your own source, implement
     * [IVideoSource.Factory].
     *
     * @param videoSourceFactory The new video source factory.
     */
    suspend fun setVideoSource(videoSourceFactory: IVideoSource.Factory) {
        videoInput.setSource(videoSourceFactory)
    }
}