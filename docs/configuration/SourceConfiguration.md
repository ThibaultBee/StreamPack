# 🎥 Source Configuration

## Setting Audio & Video Sources

You can dynamically set or change the audio and video sources of your `Streamer` object with the
`set*Source` extension functions.

```kotlin
val streamer = SingleStreamer(context)

// Set microphone and camera sources
streamer.setMicrophoneSource()
streamer.setCameraSource(context.defaultCameraId)
```

### Available Sources

**Audio:**

- [`setMicrophoneSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-microphone-source.html) (Standard device microphone)
- [`setMediaProjectionAudioSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-media-projection-audio-source.html) (Screen audio recording, Android 10+)

**Video:**

- [`setCameraSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-camera-source.html) (Standard device camera)
- [`setMediaProjectionVideoSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-media-projection-video-source.html) (Screen video recording)
- [`setBitmapSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-bitmap-source.html) (Stream a static image)

**Audio and video:**

- [`setMediaProjectionAudioVideoSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.interfaces/set-media-projection-audio-video-source.html) (Screen and audio playback recording from the same `MediaProjection`, Android 10+)

To provide your own linked audio and video sources (for example, a media player), implement
`IAudioVideoSource.Factory` and call `setAudioVideoSource`.

```kotlin
// Switch to a specific camera ID (often "0" for back, "1" for front but you should always query the camera list)
streamer.setCameraSource("0")

// Use a specific microphone and audio effects
streamer.setMicrophoneSource(
    audioSource = MediaRecorder.AudioSource.MIC,
    effects = setOf(AudioEffect.EFFECT_TYPE_NS)
)

// Capture the screen and the audio playback from a `MediaProjection`
streamer.setMediaProjectionAudioVideoSource(mediaProjection)

// Set a static image/bitmap as the video source (useful for "stream starting soon" screens)
val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.holding_image)
streamer.setBitmapSource(bitmap)
```

!!! note "The built-in source factories (`CameraSourceFactory`, `MicrophoneSourceFactory`,...) are internal. Use the `set*Source` extensions above instead."

### Custom Sources

`setAudioSource` and `setVideoSource` take a source factory ([`IAudioSource.Factory`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.audio/-i-audio-source/-factory/index.html) or [`IVideoSource.Factory`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-i-video-source/-factory/index.html)).
Use them to stream from a source that isn't provided out of the box. See the [Creating Custom Sources](../use_cases/CustomSources.md) guide.

## On-the-fly control

On a streamer object, you can retrieve the source object and cast it to the specific source:
`audioSource` (an [`IAudioSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.audio/-i-audio-source/index.html)) or `videoSource` (an [`IVideoSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-i-video-source/index.html)). This allows you to have access to specific hardware configuration on the fly while streaming.

```kotlin 
val streamer = cameraSingleStreamer(context)

// Audio source
streamer.audioInput.sourceFlow.filterNotNull().collect {
    if (this is IAudioRecordSource) {
        // Specific audio source configuration
        // Example: IAudioRecordSource specific configuration has `addEffect` method
        addEffect(AudioEffect.EFFECT_TYPE_AEC)
    }
}

// Video source
streamer.videoInput.sourceFlow.filterNotNull().collect {
    if (this is ICameraSource) {
        // Specific video source configuration
        // Example: ICameraSource specific configuration has `settings` member.
        settings.flash.setIsEnable(true)
        settings.stabilization.setIsEnableOptical(false)
    }
}
```

Here is how to cast the sources:

* [`MicrophoneSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.microphone/-microphone-source/index.html) -> [`IAudioRecordSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.audiorecord/-i-audio-record-source/index.html)
* [`MediaProjectionAudioSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.mediaprojection/-media-projection-audio-source/index.html) -> [`IMediaProjectionSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.mediaprojection/-i-media-projection-source/index.html) and [`IAudioRecordSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.audiorecord/-i-audio-record-source/index.html)
* [`CameraSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.camera/-camera-source/index.html) -> [`ICameraSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.camera/-i-camera-source/index.html)
* [`MediaProjectionVideoSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.mediaprojection/-media-projection-video-source/index.html) -> [`IMediaProjectionSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.mediaprojection/-i-media-projection-source/index.html)
