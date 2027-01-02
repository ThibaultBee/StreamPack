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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.media.projection.MediaProjection
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.thibaultbee.streampack.core.elements.sources.IAudioVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import java.util.UUID

/**
 * A factory to capture both the screen and the audio playback from the same [MediaProjection].
 *
 * The [MediaProjection] is owned by the caller: don't forget to call [MediaProjection.stop] when
 * you are done.
 *
 * @param mediaProjection the media projection shared by the audio and the video sources
 * @param overrideRotation the rotation in [android.view.Surface] rotation to force on the media
 * projection surface. If null, the rotation is taken from the device orientation.
 * @param effects the audio effects to apply if available on the device
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class MediaProjectionAudioVideoSourceFactory(
    val mediaProjection: MediaProjection,
    @RotationValue private val overrideRotation: Int? = null,
    private val effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
) : IAudioVideoSource.Factory {
    override val audioSourceFactory: IAudioSource.Factory =
        MediaProjectionAudioSourceFactory(mediaProjection, effects)

    override val videoSourceFactory: IVideoSource.Factory =
        MediaProjectionVideoSourceFactory(mediaProjection, overrideRotation)

    override fun toString(): String {
        return "MediaProjectionAudioVideoSourceFactory(mediaProjection=$mediaProjection, overrideRotation=$overrideRotation, effects=$effects)"
    }
}
