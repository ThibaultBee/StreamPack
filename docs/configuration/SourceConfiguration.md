# 🎥 Source Configuration

## Setting Audio & Video Sources

Give the initial sources to the streamer constructor, and set or change them at any time with
`setAudioSource` and `setVideoSource`. The built-in sources are in `AudioSources`, `VideoSources`
and `AudioVideoSources`.

```kotlin
// Initial sources: the constructor returns at once and sets them in the background
val streamer = SingleStreamer(
    context,
    audioSource = AudioSources.microphone(),
    videoSource = VideoSources.camera(context.defaultCameraId)
)

// Change a source later
streamer.setVideoSource(VideoSources.camera(frontCameraId))
```

The streamer's methods wait for the initial sources, so a source you set right after creating the
streamer is never replaced by an initial one. If an initial source can't be set (for example,
without the camera permission), the error is reported in `throwableFlow` and the streamer stays
usable: set another source. Call `awaitInitialized()` before reading `audioInput` or `videoInput`
directly.

### Available Sources

**Audio** (`setAudioSource`):

- [`AudioSources.microphone`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-audio-sources/microphone.html) (Standard device microphone)
- [`AudioSources.playback`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-audio-sources/playback.html) (Screen audio recording, Android 10+)

**Video** (`setVideoSource`):

- [`VideoSources.camera`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-video-sources/camera.html) (Standard device camera)
- [`VideoSources.screen`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-video-sources/screen.html) (Screen video recording)
- [`VideoSources.bitmap`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-video-sources/bitmap.html) (Stream a static image)

**Audio and video** (`setAudioVideoSource`):

- [`AudioVideoSources.screen`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources/-audio-video-sources/screen.html) (Screen and audio playback recording from the same `MediaProjection`, Android 10+)

`setAudioVideoSource` isn't atomic: it sets the video source, then the audio source. If the audio
source fails (for example, without the audio permission), the video source is already the new one
while the audio source is still the previous one, and the exception is thrown.

To provide your own linked audio and video sources (for example, a media player), implement
`IAudioVideoSource.Factory` and call `setAudioVideoSource`.

```kotlin
// Switch to a specific camera ID (often "0" for back, "1" for front but you should always query the camera list)
streamer.setVideoSource(VideoSources.camera("0"))

// Use a specific microphone and audio effects
streamer.setAudioSource(
    AudioSources.microphone(
        audioSource = MediaRecorder.AudioSource.MIC,
        effects = setOf(AudioEffect.EFFECT_TYPE_NS)
    )
)

// Capture the screen and the audio playback from a `MediaProjection`
streamer.setAudioVideoSource(AudioVideoSources.screen(mediaProjection))

// Set a static image/bitmap as the video source (useful for "stream starting soon" screens)
val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.holding_image)
streamer.setVideoSource(VideoSources.bitmap(bitmap))
```

!!! note "The built-in source factories (`CameraSourceFactory`, `MicrophoneSourceFactory`,...) are internal. Use `AudioSources`, `VideoSources` and `AudioVideoSources` instead."

### Video source resolution

The video source runs at the largest resolution of the configured outputs. You can configure a
larger output while another one streams (for example, start a 1080p recording during a 720p live).
The running output is not restarted and keeps its own resolution, but the video source has to change
its resolution. For example, the camera restarts its capture session: the video of the live freezes
shortly.

Use `setMaxResolutionHint` to avoid this change. Before the stream, set the largest resolution you
will need: the video source uses it from the start, so it doesn't change when you configure the
larger output.

```kotlin
streamer.videoInput.setMaxResolutionHint(Size(1920, 1080))
```

The resolution of the video source is never lowered during a stream, even if you remove or reconfigure
the larger output: this would freeze the video for nothing. It follows the outputs again
the next time you set a configuration or the hint after the stream.

It is a hint, not a limit: a larger output still raises the resolution of the video source, and the
resolution of the outputs doesn't change. The screen and a bitmap are scaled down to what the outputs
need, but never up. A larger resolution uses more power: only set it if you need it.

!!! note "All video outputs must still have the same fps. A custom source must support a change of resolution: see [Creating Custom Sources](../use_cases/CustomSources.md)."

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
