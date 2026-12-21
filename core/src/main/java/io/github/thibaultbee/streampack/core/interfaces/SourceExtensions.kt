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
package io.github.thibaultbee.streampack.core.interfaces

import android.Manifest
import android.graphics.Bitmap
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.thibaultbee.streampack.core.elements.sources.IAudioVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.audiorecord.AudioRecordSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.bitmap.BitmapSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.camera.CameraSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionAudioSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionAudioVideoSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.mediaprojection.MediaProjectionVideoSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.microphone.MicrophoneSourceFactory
import io.github.thibaultbee.streampack.core.elements.sources.video.IPreviewableSource
import io.github.thibaultbee.streampack.core.elements.utils.AudioSourceValue
import io.github.thibaultbee.streampack.core.elements.utils.RotationValue
import java.util.UUID

/**
 * Sets the device microphone as the new audio source.
 *
 * @param audioSource the [MediaRecorder.AudioSource] to use. By default, it is [MediaRecorder.AudioSource.CAMCORDER].
 * @param effects the audio effects to apply if available on the device. By default, acoustic echo
 * canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
 * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
 */
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
suspend fun IWithAudioSource.setMicrophoneSource(
    @AudioSourceValue audioSource: Int = MediaRecorder.AudioSource.CAMCORDER,
    effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
) {
    setAudioSource(MicrophoneSourceFactory(audioSource, effects))
}

/**
 * Sets the audio playback captured from the [MediaProjection] as the new audio source.
 *
 * @param mediaProjection the media projection
 * @param effects the audio effects to apply if available on the device. By default, acoustic echo
 * canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
 * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
 */
@RequiresApi(Build.VERSION_CODES.Q)
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
suspend fun IWithAudioSource.setMediaProjectionAudioSource(
    mediaProjection: MediaProjection,
    effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
) {
    setAudioSource(MediaProjectionAudioSourceFactory(mediaProjection, effects))
}

/**
 * Sets the camera [cameraId] as the new video source.
 *
 * Use [io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId]
 * to get the default camera id.
 *
 * @param cameraId the camera id
 */
@RequiresPermission(Manifest.permission.CAMERA)
suspend fun IWithVideoSource.setCameraSource(cameraId: String) {
    setVideoSource(CameraSourceFactory(cameraId))
}

/**
 * Sets the [Bitmap] as the new video source.
 *
 * @param bitmap the [Bitmap] to stream
 */
suspend fun IWithVideoSource.setBitmapSource(bitmap: Bitmap) {
    setVideoSource(BitmapSourceFactory(bitmap))
}

/**
 * Sets the screen captured from the [MediaProjection] as the new video source.
 *
 * @param mediaProjection the media projection
 * @param overrideRotation the rotation in [Surface] rotation ([Surface.ROTATION_0], ...) to force
 * on the media projection surface. If null, the rotation is taken from the device orientation.
 */
suspend fun IWithVideoSource.setMediaProjectionVideoSource(
    mediaProjection: MediaProjection,
    @RotationValue overrideRotation: Int? = null
) {
    setVideoSource(MediaProjectionVideoSourceFactory(mediaProjection, overrideRotation))
}

/**
 * Sets both the audio and the video sources from a single [IAudioVideoSource.Factory].
 *
 * The video source is set first, then the audio source. Audio and video are still handled by
 * independent inputs: if setting the audio source fails, the video source stays the new one.
 *
 * @param audioVideoSourceFactory the factory that provides the linked audio and video sources
 */
suspend fun <T> T.setAudioVideoSource(audioVideoSourceFactory: IAudioVideoSource.Factory)
        where T : IWithAudioSource, T : IWithVideoSource {
    setVideoSource(audioVideoSourceFactory.videoSourceFactory)
    setAudioSource(audioVideoSourceFactory.audioSourceFactory)
}

/**
 * Sets the screen and the audio playback captured from the same [MediaProjection] as the new
 * video and audio sources.
 *
 * @param mediaProjection the media projection
 * @param overrideRotation the rotation in [Surface] rotation ([Surface.ROTATION_0], ...) to force
 * on the media projection surface. If null, the rotation is taken from the device orientation.
 * @param effects the audio effects to apply if available on the device. By default, acoustic echo
 * canceler ([android.media.audiofx.AudioEffect.EFFECT_TYPE_AEC]) and noise suppressor
 * ([android.media.audiofx.AudioEffect.EFFECT_TYPE_NS]).
 */
@RequiresApi(Build.VERSION_CODES.Q)
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
suspend fun <T> T.setMediaProjectionAudioVideoSource(
    mediaProjection: MediaProjection,
    @RotationValue overrideRotation: Int? = null,
    effects: Set<UUID> = AudioRecordSourceFactory.defaultAudioEffects
) where T : IWithAudioSource, T : IWithVideoSource {
    setAudioVideoSource(
        MediaProjectionAudioVideoSourceFactory(mediaProjection, overrideRotation, effects)
    )
}

/**
 * Whether the video source has a preview.
 */
val IWithVideoSource.isPreviewable: Boolean
    get() = videoInput.sourceFlow.value is IPreviewableSource

/**
 * Sets the preview surface.
 *
 * @param surface The [Surface] used for the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 */
suspend fun IWithVideoSource.setPreview(surface: Surface) {
    (this as? IStreamer)?.awaitInitialized()
    (videoInput.sourceFlow.value as? IPreviewableSource)?.setPreview(surface)
        ?: throw IllegalStateException("Video source is not previewable")
}

/**
 * Sets a preview surface.
 *
 * @param surfaceView The [SurfaceView] used for the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 */
suspend fun IWithVideoSource.setPreview(surfaceView: SurfaceView) =
    setPreview(surfaceView.holder.surface)

/**
 * Sets a preview surface holder.
 *
 * @param surfaceHolder The [SurfaceHolder] used the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 */
suspend fun IWithVideoSource.setPreview(surfaceHolder: SurfaceHolder) =
    setPreview(surfaceHolder.surface)

/**
 * Sets a preview surface.
 *
 * @param textureView The [TextureView] used for the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 */
suspend fun IWithVideoSource.setPreview(textureView: TextureView) =
    setPreview(Surface(textureView.surfaceTexture))

/**
 * Starts video preview.
 *
 * @throws [IllegalStateException] if the video source is not previewable
 */
suspend fun IWithVideoSource.startPreview() {
    (this as? IStreamer)?.awaitInitialized()
    (videoInput.sourceFlow.value as? IPreviewableSource)?.startPreview()
        ?: throw IllegalStateException("Video source is not previewable")
}

/**
 * Sets preview surface and start video preview.
 *
 * @param surface The [Surface] used for the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 * @see [IWithVideoSource.stopPreview]
 */
suspend fun IWithVideoSource.startPreview(surface: Surface) {
    (this as? IStreamer)?.awaitInitialized()
    (videoInput.sourceFlow.value as? IPreviewableSource)?.startPreview(surface)
        ?: throw IllegalStateException("Video source is not previewable")
}

/**
 * Sets preview surface and start video preview.
 *
 * @param surfaceView The [SurfaceView] used for the source preview
 * @throws [IllegalStateException] if the video source is not previewable
 * @see [IWithVideoSource.stopPreview]
 */
@RequiresPermission(Manifest.permission.CAMERA)
suspend fun IWithVideoSource.startPreview(surfaceView: SurfaceView) =
    startPreview(surfaceView.holder.surface)

/**
 * Sets preview surface and start video preview.
 *
 * @param surfaceHolder The [SurfaceHolder] used for camera preview
 * @throws [IllegalStateException] if the video source is not previewable
 * @see [IWithVideoSource.stopPreview]
 */
@RequiresPermission(Manifest.permission.CAMERA)
suspend fun IWithVideoSource.startPreview(surfaceHolder: SurfaceHolder) =
    startPreview(surfaceHolder.surface)

/**
 * Sets preview surface and start video preview.
 *
 * @param textureView The [TextureView] used for camera preview
 * @throws [IllegalStateException] if the video source is not previewable
 * @see [IWithVideoSource.stopPreview]
 */
@RequiresPermission(Manifest.permission.CAMERA)
suspend fun IWithVideoSource.startPreview(textureView: TextureView) =
    startPreview(Surface(textureView.surfaceTexture))

/**
 * Stops video preview.
 */
suspend fun IWithVideoSource.stopPreview() {
    (this as? IStreamer)?.awaitInitialized()
    (videoInput.sourceFlow.value as? IPreviewableSource)?.stopPreview()
}
