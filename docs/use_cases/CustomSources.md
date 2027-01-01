# 🧩 Creating Custom Sources

There are 2 types of sources:

- frames are captured in a `ByteBuffer`: such as a microphone. `ByteBuffer` sources
  implement [`IAudioFrameSourceInternal`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.audio/-i-audio-frame-source-internal/index.html) (for audio) (such as [`MicrophoneSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.microphone/-microphone-source/index.html)) and
  `IVideoFrameSourceInternal` (
  for video) (not available).
- frames are passed to the encoder surface (video only): when the video source can write to
  a `Surface`. Its purpose is to improve encoder performance. For example, it suits camera and
  screen recorder. `Surface` sources implement [`ISurfaceSourceInternal`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-i-surface-source-internal/index.html) (such as [`CameraSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.camera/-camera-source/index.html)).

```mermaid
classDiagram
    class ISurfaceSourceInternal {
        <<interface>>
        +setOutput(surface: Surface)
        +getOutput() Surface
        +resetOutput()
    }
    
    class IVideoFrameSourceInternal {
        <<interface>>
        +getVideoFrame(buffer: ByteBuffer) RawFrame
    }
    
    class IVideoSource {
        <<interface>>
    }
    
    class IVideoSourceInternal {
        <<interface>>
        +startStream()
        +stopStream()
    }
    
    IVideoSourceInternal <|.. IVideoSource
    
    class ICameraSource {
        <<interface>>
        +settings: CameraSettings
    }
    
    ICameraSource <|.. IVideoSource
    
    class IPreviewableSource {
        <<interface>>
        +setPreview(surface: Surface)
        +resetPreview()
        +startPreview()
        +stopPreview()
        +startPreview(surface: Surface)
    }
    
    class CameraSource {
    }
    
    ISurfaceSourceInternal <|.. CameraSource
    IVideoSourceInternal <|.. CameraSource
    ICameraSource <|.. CameraSource
    IPreviewableSource <|.. CameraSource
    
    class IAudioFrameSourceInternal {
        <<interface>>
        +getAudioFrame(buffer: ByteBuffer) Frame
    }
    
    class IAudioSource {
        <<interface>>
    }
    class IAudioSourceInternal {
        <<interface>>
        +startStream()
        +stopStream()
    }
    IAudioSourceInternal <|.. IAudioFrameSourceInternal
    IAudioSourceInternal <|.. IAudioSource
    
    class IAudioRecordSource {
        <<interface>>
        +addEffect(effect: UUID)
        +removeEffect(effect: UUID)
    }
    
    class MicrophoneSource {
    }
    
    IAudioSourceInternal <|.. MicrophoneSource
    IAudioSource <|.. MicrophoneSource
    IAudioRecordSource <|.. MicrophoneSource
```

To create a new audio source, implements `IAudioSourceInternal`(inherits
from `IAudioFrameSource`).

To create a new video source, implements `IVideoSourceInternal` and  [`ISurfaceSourceInternal`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-i-surface-source-internal/index.html) (or
`IVideoFrameSourceInternal` - not supported). Always prefer to use a video source as a `Surface`
source if it is
possible. `IVideoFrameSourceInternal` is not usable in a streamer.
If the video source is previewable, it must implements [`IPreviewableSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-i-previewable-source/index.html). You can use the
[`AbstractPreviewableSource`](https://thibaultbee.github.io/StreamPack/api/streampack-core/io.github.thibaultbee.streampack.core.elements.sources.video/-abstract-previewable-source/index.html) class to simplify the work.

If the orientation, the mirroring or the size of the source can change while it streams, implement
`IReplaceableSurfaceSourceInternal`. On a change, call `replaceOutput` on the given
`ISurfaceOutputReplacer` with the new `ISourceInfoProvider`, and move the source to the new surface
in `switchOutput`, which also gives the size of this surface. Each frame is then drawn with the info
it has been produced with.

To let the resolution change while the source streams (for example, when a larger output is
configured during a live), implement `IResizableSurfaceSourceInternal`. `resize` gives the new
resolution and the surface to stream into: move to it without stopping the source. If it fails, the
source must go on with the previous surface. A source with its own size doesn't need it.

Without this interface, the larger output is refused with an `IllegalStateException` and the live goes
on. To add it anyway, set its resolution before the live: the source then uses it from the start and
doesn't have to change.

```kotlin
streamer.videoInput.setMaxResolutionHint(Size(1920, 1080))
```
