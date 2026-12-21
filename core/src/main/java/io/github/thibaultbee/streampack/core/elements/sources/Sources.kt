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

import android.Manifest
import android.graphics.Bitmap
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.bitmap.BitmapSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionAudioSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionAudioVideoSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionVideoSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.microphone.MicrophoneSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.utils.AudioSourceValue
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import java.util.UUID

/**
 * The built-in video sources, to pass to `setVideoSource` or to a streamer constructor.
 *
 * ```
 * streamer.setVideoSource(VideoSources.camera(context.defaultCameraId))
 * ```
 *
 * For your own source, implement [IVideoSource.Factory].
 */
object VideoSources {
    /**
     * The camera [cameraId].
     *
     * Use [io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId]
     * to get the default camera id.
     *
     * @param cameraId the camera id
     */
    @RequiresPermission(Manifest.permission.CAMERA)
    fun camera(cameraId: String): IVideoSource.Factory = CameraSourceFactory(cameraId)

    /**
     * The screen captured from the [MediaProjection].
     *
     * @param mediaProjection the media projection
     * @param overrideRotation the rotation in [Surface] rotation ([Surface.ROTATION_0], ...) to
     * force on the media projection surface. If null, the rotation is taken from the device
     * orientation.
     */
    fun screen(
        mediaProjection: MediaProjection,
        @RotationValue overrideRotation: Int? = null
    ): IVideoSource.Factory = MediaProjectionVideoSourceFactory(mediaProjection, overrideRotation)

    /**
     * A still [Bitmap].
     *
     * @param bitmap the [Bitmap] to stream
     */
    fun bitmap(bitmap: Bitmap): IVideoSource.Factory = BitmapSourceFactory(bitmap)
}

/**
 * The built-in audio sources, to pass to `setAudioSource` or to a streamer constructor.
 *
 * ```
 * streamer.setAudioSource(AudioSources.microphone())
 * ```
 *
 * For your own source, implement [IAudioSource.Factory].
 */
object AudioSources {
    /**
     * The device microphone.
     *
     * @param audioSource the [MediaRecorder.AudioSource] to use. By default, it is
     * [MediaRecorder.AudioSource.CAMCORDER].
     * @param effects the audio effects to apply if available on the device. By default, acoustic
     * echo canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
     * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun microphone(
        @AudioSourceValue audioSource: Int = MediaRecorder.AudioSource.CAMCORDER,
        effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
    ): IAudioSource.Factory = MicrophoneSourceFactory(audioSource, effects)

    /**
     * The audio playback captured from the [MediaProjection].
     *
     * @param mediaProjection the media projection
     * @param effects the audio effects to apply if available on the device. By default, acoustic
     * echo canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
     * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun playback(
        mediaProjection: MediaProjection,
        effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
    ): IAudioSource.Factory = MediaProjectionAudioSourceFactory(mediaProjection, effects)
}

/**
 * The built-in sources that provide both audio and video from a single origin, to pass to
 * `setAudioVideoSource`.
 *
 * ```
 * streamer.setAudioVideoSource(AudioVideoSources.screen(mediaProjection))
 * ```
 *
 * Each half can also be used on its own: see [IAudioVideoSource.Factory].
 */
object AudioVideoSources {
    /**
     * The screen and the audio playback captured from the same [MediaProjection].
     *
     * @param mediaProjection the media projection
     * @param overrideRotation the rotation in [Surface] rotation ([Surface.ROTATION_0], ...) to
     * force on the media projection surface. If null, the rotation is taken from the device
     * orientation.
     * @param effects the audio effects to apply if available on the device. By default, acoustic
     * echo canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
     * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun screen(
        mediaProjection: MediaProjection,
        @RotationValue overrideRotation: Int? = null,
        effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
    ): IAudioVideoSource.Factory =
        MediaProjectionAudioVideoSourceFactory(mediaProjection, overrideRotation, effects)
}
