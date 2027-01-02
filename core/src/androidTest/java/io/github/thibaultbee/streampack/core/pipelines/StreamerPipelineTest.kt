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
package io.github.thibaultbee.streampack.core.pipelines

import android.content.Context
import android.media.MediaFormat
import android.util.Log
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.elements.sources.SourceState
import io.github.thibaultbee.streampack.core.elements.sources.StubAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.StubFixedVideoSurfaceSource
import io.github.thibaultbee.streampack.core.elements.sources.StubVideoSurfaceSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSourceInternal
import io.github.thibaultbee.streampack.core.elements.sources.video.DefaultSourceInfoProvider
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSourceInternal
import io.github.thibaultbee.streampack.core.elements.utils.extensions.sourceConfig
import io.github.thibaultbee.streampack.core.pipelines.outputs.createStubAudioConfigurableOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.createStubOutput
import io.github.thibaultbee.streampack.core.pipelines.outputs.createStubVideoConfigurableOutput
import io.github.thibaultbee.streampack.core.utils.ExecutorRecordingDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

@OptIn(InternalStreamPackApi::class)
class StreamerPipelineTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private lateinit var streamerPipeline: StreamerPipeline

    @After
    fun tearDown() {
        try {
            streamerPipeline.releaseBlocking()
            Log.d(TAG, "StreamerPipeline released")
        } catch (_: Throwable) {
        }
    }

    private suspend fun buildStreamerPipeline(
        context: Context,
        audioSource: IAudioSource.Factory?,
        videoSource: IVideoSource.Factory?,
        audioInputMode: AudioInputMode = AudioInputMode.PUSH,
        dispatcherProvider: IDispatcherProvider = DispatcherProvider()
    ): StreamerPipeline {
        val pipeline = StreamerPipeline(
            context,
            withAudio = audioSource != null,
            withVideo = videoSource != null,
            audioInputMode = audioInputMode,
            dispatcherProvider = dispatcherProvider
        )
        audioSource?.let { pipeline.setAudioSource(it) }
        videoSource?.let { pipeline.setVideoSource(it) }
        return pipeline
    }

    // Test on source
    @Test
    fun testStartStreamSources() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.createStubOutput()

        val audioSource = streamerPipeline.audioInput.sourceFlow.value as IAudioSourceInternal
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as IVideoSourceInternal

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertTrue(audioSource.stateFlow.value.isStreaming)
        assertTrue(videoSource.stateFlow.value.isStreaming)

        streamerPipeline.stopStream()
        assertFalse(streamerPipeline.isStreamingFlow.first { !it })
        assertFalse(audioSource.stateFlow.value.isStreaming)
        assertFalse(videoSource.stateFlow.value.isStreaming)
    }

    @Test
    fun testSourceInterruptionIsRelayedAndKept() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.createStubOutput()
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource
        val interrupted = SourceState.Interrupted(SourceState.Reason.IN_USE_BY_ANOTHER_APP)

        streamerPipeline.startStream()
        assertEquals(
            SourceState.Streaming,
            streamerPipeline.videoInput.sourceStateFlow.first { it == SourceState.Streaming }
        )

        // Another app takes the camera
        videoSource.interrupt(SourceState.Reason.IN_USE_BY_ANOTHER_APP)
        assertEquals(
            interrupted,
            streamerPipeline.videoInput.sourceStateFlow.first { it is SourceState.Interrupted }
        )
        assertFalse(streamerPipeline.videoInput.isStreamingFlow.first { !it })

        // Stopping the input after the interruption keeps its reason
        streamerPipeline.stopStream()
        assertEquals(interrupted, videoSource.stateFlow.value)
        assertEquals(interrupted, streamerPipeline.videoInput.sourceStateFlow.value)
    }

    @Test
    fun testSilencedSourceKeepsStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubOutput()
        val audioSource = streamerPipeline.audioInput.sourceFlow.value as StubAudioSource

        streamerPipeline.startStream()
        audioSource.interrupt(SourceState.Reason.SILENCED)
        assertEquals(
            SourceState.Interrupted(SourceState.Reason.SILENCED),
            streamerPipeline.audioInput.sourceStateFlow.first { it is SourceState.Interrupted }
        )

        // A silenced source still delivers (silent) frames: nothing stops
        assertTrue(audioSource.stateFlow.value.isStreaming)
        assertTrue(streamerPipeline.audioInput.isStreamingFlow.value)
        assertTrue(output.isStreamingFlow.value)
    }

    // Test on create/release output
    @Test
    fun testCreateOutputAfterRelease() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.release()
        try {
            streamerPipeline.createStubOutput()
            fail("StreamerPipeline should not create an output once released")
        } catch (_: Throwable) {
        }
    }

    @Test
    fun testReleaseOutput() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubOutput()
        val audioSource = streamerPipeline.audioInput.sourceFlow.value as IAudioSourceInternal
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as IVideoSourceInternal

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.value)
        assertTrue(output.isStreamingFlow.value)

        // Releasing a streaming output removes it from the pipeline and stops the inputs
        output.release()
        assertFalse(streamerPipeline.isStreamingFlow.value)
        assertFalse(audioSource.stateFlow.value.isStreaming)
        assertFalse(videoSource.stateFlow.value.isStreaming)

        // The pipeline has no output anymore
        try {
            streamerPipeline.startStream()
            fail("StreamerPipeline should not start without output")
        } catch (_: Throwable) {
        }
    }

    // Test on config
    @Test
    fun testWith2CompatibleAudioCodecConfig() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubAudioConfigurableOutput()
        val secondOutput = streamerPipeline.createStubAudioConfigurableOutput()

        firstOutput.setAudioCodecConfig(AudioCodecConfig(startBitrate = 128_000))

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        secondOutput.setAudioCodecConfig(AudioCodecConfig(startBitrate = 64_000))
    }

    @Test
    fun testWith2IncompatibleAudioCodecConfig() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubAudioConfigurableOutput()
        val secondOutput = streamerPipeline.createStubAudioConfigurableOutput()

        firstOutput.setAudioCodecConfig(AudioCodecConfig(sampleRate = 48000))

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        try {
            secondOutput.setAudioCodecConfig(AudioCodecConfig(sampleRate = 44100))
            fail("StreamerPipeline should not accept incompatible audio config")
        } catch (_: Throwable) {
        }
    }

    @Test
    fun testWith2CompatibleVideoCodecConfig() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()

        firstOutput.setVideoCodecConfig(VideoCodecConfig(mimeType = MediaFormat.MIMETYPE_VIDEO_AVC))

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        secondOutput.setVideoCodecConfig(VideoCodecConfig(mimeType = MediaFormat.MIMETYPE_VIDEO_HEVC))
    }

    @Test
    fun testWith2IncompatibleVideoCodecConfig() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()

        firstOutput.setVideoCodecConfig(VideoCodecConfig(fps = 30))

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        try {
            secondOutput.setVideoCodecConfig(VideoCodecConfig(fps = 25))
            fail("StreamerPipeline should not accept incompatible video config")
        } catch (_: Throwable) {
        }
    }

    // Test on video source resolution
    @Test
    fun testLargerVideoOutputWhileStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource

        firstOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1280, 720)))
        firstOutput.startStream()
        val previousSurface = requireNotNull(videoSource.getOutput())

        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))

        // The source has moved to a larger surface and nothing has stopped
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)
        val newSurface = requireNotNull(videoSource.getOutput())
        assertNotSame(previousSurface, newSurface)
        assertTrue(newSurface.isValid)
        assertFalse(previousSurface.isValid)
        assertTrue(videoSource.stateFlow.value.isStreaming)
        assertTrue(streamerPipeline.videoInput.isStreamingFlow.value)
        assertTrue(firstOutput.isStreamingFlow.value)

        // Releasing the larger output doesn't resize the source again
        secondOutput.release()
        assertSame(newSurface, videoSource.getOutput())
    }

    @Test
    fun testFailedResizeKeepsStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource
        val largeConfig = VideoCodecConfig(resolution = Size(1920, 1080))

        firstOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1280, 720)))
        firstOutput.startStream()
        val surface = requireNotNull(videoSource.getOutput())

        videoSource.resizeError = IllegalStateException("Can't resize")
        try {
            secondOutput.setVideoCodecConfig(largeConfig)
            fail("The error of the source should be thrown")
        } catch (_: IllegalStateException) {
        }
        assertSame(surface, videoSource.getOutput())
        assertTrue(surface.isValid)
        assertTrue(firstOutput.isStreamingFlow.value)

        // It can be retried
        secondOutput.setVideoCodecConfig(largeConfig)
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)
    }

    @Test
    fun testRefuseVideoResizeIfNotSupportedBySource() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubFixedVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val videoSource =
            streamerPipeline.videoInput.sourceFlow.value as StubFixedVideoSurfaceSource

        firstOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1280, 720)))
        firstOutput.startStream()

        try {
            secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))
            fail("The resolution of the source can't change while streaming")
        } catch (_: IllegalStateException) {
        }
        assertEquals(Size(1280, 720), videoSource.configurationFlow.value?.resolution)
        assertTrue(firstOutput.isStreamingFlow.value)

        // It is possible once stopped
        firstOutput.stopStream()
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)
    }

    @Test
    fun testMaxResolutionHint() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.videoInput.setMaxResolutionHint(Size(1920, 1080))
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource

        firstOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1280, 720)))
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)
        firstOutput.startStream()
        val surface = videoSource.getOutput()

        // Expected: the source already has the right resolution
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))
        assertSame(surface, videoSource.getOutput())

        // It is not a limit
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(3840, 2160)))
        assertEquals(Size(3840, 2160), videoSource.configurationFlow.value?.resolution)
        assertTrue(firstOutput.isStreamingFlow.value)
    }

    @Test
    fun testVideoResolutionIsNotLoweredWhileStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val secondOutput = streamerPipeline.createStubVideoConfigurableOutput()
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource

        firstOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1280, 720)))
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))
        firstOutput.startStream()
        val surface = videoSource.getOutput()

        // The source stays at 1080p when the idle output needs less
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(640, 480)))
        assertSame(surface, videoSource.getOutput())
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)

        // So it is already large enough to go back to 1080p
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(1920, 1080)))
        assertSame(surface, videoSource.getOutput())
        assertTrue(firstOutput.isStreamingFlow.value)

        // Once stopped, the source follows the next configuration
        firstOutput.stopStream()
        assertEquals(Size(1920, 1080), videoSource.configurationFlow.value?.resolution)
        secondOutput.setVideoCodecConfig(VideoCodecConfig(resolution = Size(640, 480)))
        assertEquals(Size(1280, 720), videoSource.configurationFlow.value?.resolution)
    }

    // Test on source output
    @Test
    fun testReplaceSourceOutputWhileStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubVideoConfigurableOutput()
        output.setVideoCodecConfig(VideoCodecConfig())
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource

        streamerPipeline.startStream()
        val previousSurface = requireNotNull(videoSource.getOutput())
        videoSource.changeInfoProvider(DefaultSourceInfoProvider(isMirror = true))

        val newSurface = requireNotNull(videoSource.getOutput())
        assertNotSame(previousSurface, newSurface)
        assertTrue(newSurface.isValid)
        assertFalse(previousSurface.isValid)
        assertTrue(streamerPipeline.videoInput.isStreamingFlow.value)
    }

    @Test
    fun testFailedSourceOutputReplacementKeepsThePreviousOutput() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            audioSource = null,
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubVideoConfigurableOutput()
        output.setVideoCodecConfig(VideoCodecConfig())
        val videoSource = streamerPipeline.videoInput.sourceFlow.value as StubVideoSurfaceSource
        val previousSurface = requireNotNull(videoSource.getOutput())

        var hasFailed = false
        try {
            videoSource.changeInfoProvider(DefaultSourceInfoProvider(isMirror = true)) {
                throw IllegalStateException("Can't switch")
            }
        } catch (_: IllegalStateException) {
            hasFailed = true
        }

        assertTrue(hasFailed)
        assertSame(previousSurface, videoSource.getOutput())
        assertTrue(previousSurface.isValid)
    }

    // Test on start/stop stream
    // No output
    @Test
    fun testWithoutOutput() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )

        try {
            streamerPipeline.startStream()
            fail("StreamerPipeline should not start without output")
        } catch (_: Throwable) {
        }
    }

    // Single output
    @Test
    fun testStartStreamSingleOutput() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubOutput()

        output.startStream()
        // The output starts consuming through its connection: the pipeline is started synchronously.
        assertTrue(streamerPipeline.isStreamingFlow.value)
        assertTrue(output.isStreamingFlow.value)

        output.stopStream()
        assertFalse(streamerPipeline.isStreamingFlow.value)
        assertFalse(output.isStreamingFlow.value)
    }

    @Test
    fun testAudioFramesReachTheOutput() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubOutput(withVideo = false)
        val config = AudioCodecConfig().sourceConfig
        output.setAudioSourceConfig(config)

        output.startStream()
        assertNotNull(output.audioFrameFlow.filterNotNull().first())
        output.stopStream()
    }

    @Test
    fun testRefuseAudioConfigChangeWhileAnOutputStreams() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val streamingOutput = streamerPipeline.createStubOutput(withVideo = false)
        streamingOutput.setAudioSourceConfig(AudioCodecConfig(sampleRate = 44100).sourceConfig)
        streamingOutput.startStream()
        streamingOutput.invalidateAudioSourceConfig() // no constraint anymore, but still streaming

        val other = streamerPipeline.createStubAudioConfigurableOutput()
        try {
            other.setAudioCodecConfig(AudioCodecConfig(sampleRate = 48000))
            fail("StreamerPipeline should not change the audio config while an output streams")
        } catch (_: Throwable) {
        }
        streamingOutput.stopStream()
    }

    // Multiple outputs
    @Test
    fun testStartStreamAllOutputs() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubOutput()
        val secondOutput = streamerPipeline.createStubOutput()

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertTrue(firstOutput.isStreamingFlow.value)
        assertTrue(secondOutput.isStreamingFlow.value)

        streamerPipeline.stopStream()
        assertFalse(streamerPipeline.isStreamingFlow.first { !it })
        assertFalse(firstOutput.isStreamingFlow.first { !it })
        assertFalse(secondOutput.isStreamingFlow.first { !it })
    }

    @Test
    fun testStartStreamOneOfMultipleOutputs() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubOutput()
        val secondOutput = streamerPipeline.createStubOutput()

        firstOutput.startStream()

        // Second output should not start streaming
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertTrue(firstOutput.isStreamingFlow.value)
        assertFalse(secondOutput.isStreamingFlow.value)

        firstOutput.stopStream()
        assertFalse(streamerPipeline.isStreamingFlow.first { !it })
        assertFalse(firstOutput.isStreamingFlow.first { !it })
        assertFalse(secondOutput.isStreamingFlow.value)
    }

    @Test
    fun testStartStreamAllOutputsStopStreamOne() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubOutput()
        val secondOutput = streamerPipeline.createStubOutput()

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertTrue(firstOutput.isStreamingFlow.value)
        assertTrue(secondOutput.isStreamingFlow.value)

        // The second output still consumes the inputs
        firstOutput.stopStream()
        assertTrue(streamerPipeline.isStreamingFlow.value)
        assertFalse(firstOutput.isStreamingFlow.value)
        assertTrue(secondOutput.isStreamingFlow.value)
    }

    @Test
    fun testStopAudioAndVideoOnlyOutputs() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val firstOutput = streamerPipeline.createStubOutput(withVideo = false)
        val secondOutput = streamerPipeline.createStubOutput(withAudio = false)

        streamerPipeline.startStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertTrue(firstOutput.isStreamingFlow.value)
        assertTrue(secondOutput.isStreamingFlow.value)

        // Stops only audio output
        firstOutput.stopStream()
        assertTrue(streamerPipeline.isStreamingFlow.first { it })
        assertFalse(firstOutput.isStreamingFlow.value)
        assertTrue(secondOutput.isStreamingFlow.value)

        // Stops only video output
        secondOutput.stopStream()
        assertFalse(streamerPipeline.isStreamingFlow.first { !it })
        assertFalse(firstOutput.isStreamingFlow.value)
        assertFalse(secondOutput.isStreamingFlow.value)
    }

    // Test on destructive methods
    @Test
    fun testStopStream() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.stopStream()
    }

    @Test
    fun testRelease() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        streamerPipeline.release()
    }

    @Test
    fun testReleaseWhileStreaming() = runTest {
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory()
        )
        val output = streamerPipeline.createStubOutput()
        streamerPipeline.startStream()

        streamerPipeline.release()
        assertFalse(output.isStreamingFlow.value)
    }

    @Test
    fun testReleaseShutsDownItsDispatchers() = runTest {
        val dispatcherProvider = ExecutorRecordingDispatcherProvider()
        streamerPipeline = buildStreamerPipeline(
            context,
            StubAudioSource.Factory(),
            StubVideoSurfaceSource.Factory(),
            dispatcherProvider = dispatcherProvider
        )
        streamerPipeline.createStubOutput()
        streamerPipeline.startStream()
        streamerPipeline.stopStream()
        streamerPipeline.release()

        assertTrue(dispatcherProvider.executors.isNotEmpty())
        dispatcherProvider.executors.forEach {
            assertTrue("Executor still running: $it", it.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    companion object {
        private const val TAG = "StreamerPipelineTest"
    }
}
