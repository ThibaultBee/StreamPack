package io.github.thibaultbee.streampack.app.utils

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import io.github.thibaultbee.streampack.app.data.rotation.RotationRepository
import io.github.thibaultbee.streampack.app.data.storage.DataStoreRepository
import io.github.thibaultbee.streampack.core.elements.sources.AudioSources
import io.github.thibaultbee.streampack.core.elements.sources.VideoSources
import io.github.thibaultbee.streampack.core.elements.sources.camera.extensions.defaultCameraId
import io.github.thibaultbee.streampack.core.streamers.single.IAudioSingleStreamer
import io.github.thibaultbee.streampack.core.streamers.single.IVideoSingleStreamer
import io.github.thibaultbee.streampack.core.streamers.single.SingleStreamer
import io.github.thibaultbee.streampack.core.streamers.single.VideoOnlySingleStreamer
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class StreamerFactory(
    private val application: Application,
    private val storageRepository: DataStoreRepository,
    private val rotationRepository: RotationRepository
) {
    suspend fun build(withAudio: Boolean): IVideoSingleStreamer {
        val rotation = rotationRepository.rotationFlow.first()

        val streamer = if (withAudio) {
            SingleStreamer(application, defaultRotation = rotation)
        } else {
            VideoOnlySingleStreamer(application, defaultRotation = rotation)
        }

        try {
            if (ActivityCompat.checkSelfPermission(
                    application, Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                streamer.setVideoSource(VideoSources.camera(application.defaultCameraId))
            }

            storageRepository.videoConfigFlow.first()?.let {
                streamer.setVideoConfig(it)
            }

            if (ActivityCompat.checkSelfPermission(
                    application, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                val audioStreamer = streamer as? IAudioSingleStreamer
                audioStreamer?.let {
                    it.setAudioSource(AudioSources.microphone())
                    storageRepository.audioConfigFlow.first()?.let { config ->
                        it.setAudioConfig(config)
                    }
                }
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) { streamer.release() }
            throw t
        }

        return streamer
    }
}
