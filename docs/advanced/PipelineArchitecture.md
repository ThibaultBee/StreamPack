# 🔌 Pipeline architecture

A `StreamerPipeline` has one video input and one audio input, and they are shared by every
`Pipeline output` (RTMP, file,...). Each output gets a **connection** that holds one **consumer**
per medium it uses. A consumer is the output's handle on an input.

`InputConsumers<C>` does the sharing: it merges the consumers' configurations, starts the input
with the first started consumer and stops it with the last one.

```mermaid
flowchart BT
    subgraph StreamerPipeline
        subgraph VideoConsumers
            VideoInput[VideoInput]
            VideoInputConsumers["InputConsumers#lt;VideoSourceConfig#gt;"]
        end
        subgraph AudioConsumers
            AudioInput[AudioInput]
            AudioInputConsumers["InputConsumers#lt;AudioSourceConfig#gt;"]
        end

        subgraph Connection1[PipelineConnection - output 1]
            VideoConsumer1[VideoConsumer]
            AudioConsumer1[AudioConsumer]
        end
        subgraph Connection2[PipelineConnection - output 2]
            VideoConsumer2[VideoConsumer]
            AudioConsumer2[AudioConsumer]
        end

        VideoConsumer1 --> VideoInputConsumers
        VideoConsumer2 --> VideoInputConsumers
        AudioConsumer1 --> AudioInputConsumers
        AudioConsumer2 --> AudioInputConsumers
    end
```

## The pieces

| Class                                         | One per          | Role                                                                                                                                                  |
|-----------------------------------------------|------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------|
| `StreamerPipeline`                            | pipeline         | Owns `VideoConsumers` and `AudioConsumers`. Creates a `PipelineConnection` per output.                                                                |
| `PipelineConnection` (`IPipelineConnection`)  | output           | Holds the output's `audio` and `video` consumers. Either is `null` for an audio-only or video-only output. `close()` closes video first, then audio.   |
| `VideoConsumer` (`IVideoPipelineConsumer`)    | output and video | `setSourceConfig`, `invalidateSourceConfig`, `start`, `stop`, `addSurface`, `removeSurface`, `setSurfaceEnabled`, `close`. At most one surface.       |
| `AudioConsumer` (`IAudioPipelineConsumer`)    | output and audio | `SyncAudioConsumer` in push mode (`start(sink)`), `AsyncAudioConsumer` in callback mode (the output pulls the frames).                                |
| `VideoConsumers`                              | pipeline         | Owns `VideoInput`. Creates the video consumers with `createConsumer()` and keeps each consumer's surface.                                             |
| `AudioConsumers`                              | pipeline         | Owns `AudioInput`. Creates the audio consumers with `createConsumer()`, keeps the push sinks and delivers each frame to them.                          |
| `InputConsumers<C>`                           | input            | Generic sharing logic: registered and started consumers, their configurations, starting and stopping the input. Sees consumers only as keys (`Any`). |

`VideoConsumer` and `AudioConsumer` are inner classes of `VideoConsumers` and `AudioConsumers`,
even though the connection holds them.

## Lifecycle of a consumer

1. **Create**: `createConsumer()` builds it and registers it. In callback mode, it throws if
   another output already consumes audio.
2. **Configure**: `setSourceConfig(config)` merges `config` with the other consumers'
   configurations and applies the result to the input. `invalidateSourceConfig()`
   removes it. While the input streams, it only changes if an output needs a larger video
   resolution: the processor scales the frames for the running outputs. It is never lowered during
   a stream.
3. **Start**: `start()` marks it as started. The first started consumer starts the input. An audio
   consumer in push mode also adds its sink.
4. **Stop**: `stop()` marks it as stopped. The last started consumer stops the input.
5. **Close**: `close()` stops it, removes its surface (video) and unregisters it. Any later call
   throws "Connection is closed".

## Threading

* Each `InputConsumers` has its own `Mutex`, so the audio and video inputs never wait for each
  other. The configurations and started consumers only change under it.
* The registered consumers are guarded by `synchronized`.
* The video surfaces and the audio sinks are `AtomicReference`s to immutable maps. Writers swap in a
  new map. Readers (the video input rebuilding its outputs, the audio frame delivery) read a
  consistent snapshot without a lock.

## Audio modes

* **Push** (`AudioInputMode.PUSH`): any number of outputs. Each frame goes to every started sink, in
  start order. Each sink gets its own copy of the frame.
* **Callback** (`AudioInputMode.CALLBACK`): a single output. It pulls the frames through its frame
  requested listener.
