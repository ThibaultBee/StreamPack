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
package io.github.thibaultbee.streampack.core.pipelines.outputs.encoding

import android.content.Context
import android.util.Log
import androidx.core.net.toFile
import androidx.test.platform.app.InstrumentationRegistry
import io.github.thibaultbee.streampack.core.configuration.mediadescriptor.UriMediaDescriptor
import io.github.thibaultbee.streampack.core.elements.data.Frame
import io.github.thibaultbee.streampack.core.elements.encoders.AudioCodecConfig
import io.github.thibaultbee.streampack.core.elements.encoders.VideoCodecConfig
import io.github.thibaultbee.streampack.core.elements.endpoints.DummyEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.DummyEndpointDummyFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.DummyEndpointFactory
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpoint
import io.github.thibaultbee.streampack.core.elements.endpoints.IEndpointInternal
import io.github.thibaultbee.streampack.core.elements.utils.extensions.displayRotation
import io.github.thibaultbee.streampack.core.elements.utils.extensions.sourceConfig
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.DispatcherProvider.Companion.THREAD_NAME_ENCODER_OUTPUT_PREFIX
import io.github.thibaultbee.streampack.core.pipelines.IDispatcherProvider
import io.github.thibaultbee.streampack.core.pipelines.outputs.FakePipelineConnection
import io.github.thibaultbee.streampack.core.pipelines.outputs.isStreaming
import io.github.thibaultbee.streampack.core.pipelines.outputs.releaseBlocking
import io.github.thibaultbee.streampack.core.utils.ExecutorRecordingDispatcherProvider
import io.github.thibaultbee.streampack.core.utils.FakeRawFrame
import io.github.thibaultbee.streampack.core.utils.InternalStreamPackApi
import io.github.thibaultbee.streampack.core.utils.waitUntil
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

@OptIn(InternalStreamPackApi::class)
class EncodingPipelineOutputTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().context
    private lateinit var output: EncodingPipelineOutput
    private lateinit var connection: FakePipelineConnection

    private val descriptor by lazy { UriMediaDescriptor("file://test.mp4") }

    @After
    fun tearDown() {
        try {
            Log.e(TAG, "Release")
            output.releaseBlocking()
        } catch (t: Throwable) {
            Log.e(TAG, "Release failed with $t", t)
        }
        descriptor.uri.toFile().delete()
    }

    private fun createOutput(
        endpointFactory: IEndpoint.Factory,
        withAudio: Boolean = true,
        withVideo: Boolean = true,
        dispatcherProvider: IDispatcherProvider = DispatcherProvider()
    ): EncodingPipelineOutput {
        connection = FakePipelineConnection(withAudio, withVideo)
        return EncodingPipelineOutput(
            context = context,
            connection = connection,
            endpointFactory = endpointFactory,
            defaultRotation = context.displayRotation,
            dispatcherProvider = dispatcherProvider
        )
    }

    @Test
    fun testOpenClose() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.open(descriptor)
        assertTrue(output.isOpenFlow.value)
        output.close()
        assertFalse(output.isOpenFlow.value)
    }

    @Test
    fun testSetAudioCodecConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        assertNull(output.audioCodecConfigFlow.value)

        output.setAudioCodecConfig(AudioCodecConfig())
        val sourceConfig = requireNotNull(connection.audio).sourceConfig
        assertNotNull(sourceConfig)
        assertEquals(AudioCodecConfig().sourceConfig, sourceConfig)
    }

    @Test
    fun testSetAudioCodecConfigAndReject() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        requireNotNull(connection.audio).onSetSourceConfig = { throw Exception() }
        try {
            output.setAudioCodecConfig(AudioCodecConfig())
            fail("Should throw an exception")
        } catch (_: Throwable) {
            assertNull(output.audioCodecConfigFlow.value)
        }
    }

    @Test
    fun testSetVideoCodecConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        assertNull(output.videoCodecConfigFlow.value)

        output.setVideoCodecConfig(VideoCodecConfig())
        val sourceConfig = requireNotNull(connection.video).sourceConfig
        assertNotNull(sourceConfig)
        assertEquals(VideoCodecConfig().sourceConfig, sourceConfig)
    }

    @Test
    fun testSetSameVideoCodecConfigReachesThePipeline() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        var numOfSourceConfigs = 0
        requireNotNull(connection.video).onSetSourceConfig = { numOfSourceConfigs++ }

        // The video source may have to go back to the resolution of this output
        output.setVideoCodecConfig(VideoCodecConfig())
        val surface = requireNotNull(connection.video).surface
        output.setVideoCodecConfig(VideoCodecConfig())
        assertEquals(2, numOfSourceConfigs)

        // The encoder is not configured again
        assertEquals(surface, requireNotNull(connection.video).surface)
    }

    @Test
    fun testSetVideoCodecConfigAndReject() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        requireNotNull(connection.video).onSetSourceConfig = { throw Exception() }
        try {
            output.setVideoCodecConfig(VideoCodecConfig())
            fail("Should throw an exception")
        } catch (_: Throwable) {
            assertNull(output.videoCodecConfigFlow.value)
            assertNull(requireNotNull(connection.video).surface)
        }
    }

    @Test
    fun testInvalidateAudioCodecConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.setAudioCodecConfig(AudioCodecConfig())

        output.invalidateAudioCodecConfig()
        assertNull(output.audioCodecConfigFlow.value)
        assertNull(requireNotNull(connection.audio).sourceConfig)
    }

    @Test
    fun testInvalidateVideoCodecConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.setVideoCodecConfig(VideoCodecConfig())

        output.invalidateVideoCodecConfig()
        assertNull(output.videoCodecConfigFlow.value)
        assertNull(requireNotNull(connection.video).sourceConfig)
        assertNull(requireNotNull(connection.video).surface)
    }

    @Test
    fun testStartStreamWithoutConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        try {
            output.startStream(descriptor)
            fail("Should throw an exception")
        } catch (_: Throwable) {
            assertFalse(output.isStreaming)
        }
    }

    @Test
    fun testStartStreamWithAudioConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withVideo = false)

        output.setAudioCodecConfig(AudioCodecConfig())
        output.startStream(descriptor)
    }

    @Test
    fun testStartStreamWithVideoConfig() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)

        output.setVideoCodecConfig(VideoCodecConfig())
        output.startStream(descriptor)
    }

    @Test
    fun testStartStream() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)

        output.setVideoCodecConfig(VideoCodecConfig()) // at least one config is needed

        assertFalse(output.isStreaming)

        output.startStream(descriptor)
        assertTrue(requireNotNull(connection.video).isStarted)
        assertTrue(output.isOpenFlow.value)
        assertTrue(output.isStreaming)
        output.stopStream()
        assertTrue(output.isOpenFlow.value)
        assertFalse(output.isStreaming)
        output.close()
        assertFalse(output.isOpenFlow.value)
    }

    @Test
    fun testStartStreamAndReject() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)

        output.setVideoCodecConfig(VideoCodecConfig()) // at least one config is needed

        assertFalse(output.isStreaming)
        requireNotNull(connection.video).onStart = {
            throw Exception()
        }
        try {
            output.startStream(descriptor)
            fail("Should throw an exception")
        } catch (_: Throwable) {
            assertFalse(output.isOpenFlow.value)
            assertFalse(output.isStreaming)
            assertFalse(requireNotNull(connection.video).isSurfaceEnabled)
        }
    }

    @Test
    fun testStartStreamVideoCodecSurface() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)
        val video = requireNotNull(connection.video)
        assertNull(video.surface)

        output.setVideoCodecConfig(VideoCodecConfig())
        waitUntil { video.surface != null }
        val firstSurface = video.surface
        assertNotNull(firstSurface)
        assertFalse(video.isSurfaceEnabled)

        output.startStream(descriptor)
        assertTrue(video.isSurfaceEnabled)
        output.stopStream()

        // The encoder is reset after a stop: a new surface is registered, disabled.
        waitUntil { (video.surface != null) && (video.surface != firstSurface) }
        val secondSurface = video.surface
        assertNotNull(secondSurface)
        assertNotEquals(firstSurface, secondSurface)
        assertFalse(video.isSurfaceEnabled)
    }

    @Test
    fun testStopStreamStopsDrawingBeforeTheEncoderIsReset() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)
        output.setVideoCodecConfig(VideoCodecConfig())
        output.startStream(descriptor)
        output.stopStream()
        waitUntil { connection.events.count { it == "video.addSurface" } == 2 }

        assertEquals(
            listOf(
                "video.setSourceConfig",
                "video.addSurface",
                "video.start",
                "video.setSurfaceEnabled(true)",
                "video.setSurfaceEnabled(false)",
                "video.stop",
                "video.removeSurface",
                "video.addSurface"
            ),
            connection.events
        )
    }

    @Test
    fun testIsStreamingOnlyOnceStarted() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory(), withAudio = false)
        output.setVideoCodecConfig(VideoCodecConfig())

        val isStreamingWhenEnabled = mutableListOf<Boolean>()
        requireNotNull(connection.video).onSetSurfaceEnabled = {
            isStreamingWhenEnabled += output.isStreaming
        }
        output.startStream(descriptor)
        assertTrue(output.isStreaming)
        output.stopStream()
        assertFalse(output.isStreaming)

        // Not streaming yet when the surface is enabled, not streaming anymore when it is disabled
        assertEquals(listOf(false, false), isStreamingWhenEnabled)
    }

    @Test
    fun testReleaseClosesTheConnection() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.setAudioCodecConfig(AudioCodecConfig())
        output.setVideoCodecConfig(VideoCodecConfig())
        output.startStream(descriptor)

        output.release()

        assertTrue(connection.isClosed)
        assertNull(requireNotNull(connection.video).surface)
        assertFalse(requireNotNull(connection.audio).isStarted)
        assertFalse(requireNotNull(connection.video).isStarted)
    }

    @Test
    fun testClose() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.close()
    }

    @Test
    fun testStopStreamOnly() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.stopStream()
    }

    @Test
    fun testReleaseOnly() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        output.release()
    }

    @Test
    fun testReleaseShutsDownItsDispatchers() = runTest {
        val dispatcherProvider = ExecutorRecordingDispatcherProvider()
        output = createOutput(
            endpointFactory = DummyEndpointFactory(),
            dispatcherProvider = dispatcherProvider
        )
        output.setAudioCodecConfig(AudioCodecConfig())
        output.setVideoCodecConfig(VideoCodecConfig())
        output.startStream(descriptor)
        output.stopStream()
        output.release()

        assertTrue(dispatcherProvider.executors.isNotEmpty())
        dispatcherProvider.executors.forEach {
            assertTrue("Executor still running: $it", it.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun testReleaseWhileTheEndpointWrites() = runBlocking {
        val dispatcherProvider = ExecutorRecordingDispatcherProvider()
        val endpoint = BlockingWriteEndpoint()
        output = createOutput(
            endpointFactory = object : IEndpoint.Factory {
                override fun create(context: Context, dispatcherProvider: IDispatcherProvider) =
                    endpoint
            },
            withVideo = false,
            dispatcherProvider = dispatcherProvider
        )
        output.setAudioCodecConfig(AudioCodecConfig())
        output.startStream(descriptor)

        var timestampInUs = 0L
        withTimeout(5000.milliseconds) {
            while (!endpoint.isWriting.isCompleted) {
                runCatching {
                    output.queueAudioFrame(
                        FakeRawFrame(ByteBuffer.allocateDirect(4096), timestampInUs)
                    )
                }
                timestampInUs += 23_220
                delay(10.milliseconds)
            }
        }
        output.release()

        assertEquals(0, dispatcherProvider.rejections(THREAD_NAME_ENCODER_OUTPUT_PREFIX))
    }

    /** Never returns from [write] until cancelled. */
    private class BlockingWriteEndpoint(private val endpoint: DummyEndpoint = DummyEndpoint()) :
        IEndpointInternal by endpoint {
        val isWriting = CompletableDeferred<Unit>()

        override suspend fun write(frame: Frame, streamPid: Int) {
            isWriting.complete(Unit)
            awaitCancellation()
        }
    }

    // Tests on inputs

    @Test
    fun testSetVideoCodecSurface() = runTest {
        output = createOutput(endpointFactory = DummyEndpointFactory())
        val video = requireNotNull(connection.video)
        assertNull(video.surface)

        output.setVideoCodecConfig(VideoCodecConfig())
        waitUntil { video.surface != null }
        val firstSurface = video.surface
        assertNotNull(firstSurface)

        output.setVideoCodecConfig(VideoCodecConfig()) // Same config the surface should be the same
        val secondSurface = video.surface
        assertNotNull(secondSurface)
        assertEquals(firstSurface, secondSurface)

        output.setVideoCodecConfig(VideoCodecConfig(fps = 24))
        waitUntil { (video.surface != null) && (video.surface != firstSurface) }
        val thirdSurface = video.surface
        assertNotNull(thirdSurface)
        assertNotEquals(firstSurface, thirdSurface)
    }

    @Test
    fun testQueueAudioFrame() = runTest {
        val dummyEndpoint = DummyEndpoint()
        output = createOutput(
            endpointFactory = DummyEndpointDummyFactory(dummyEndpoint),
            withVideo = false,
        )

        try {
            output.queueAudioFrame(
                FakeRawFrame(
                    ByteBuffer.allocateDirect(16384),
                    Random.nextLong()
                )
            )
            fail("Should throw an exception")
        } catch (_: Throwable) {
        }

        output.setAudioCodecConfig(AudioCodecConfig())
        output.startStream(descriptor)

        output.queueAudioFrame(
            FakeRawFrame(
                ByteBuffer.allocateDirect(16384),
                Random.nextLong()
            )
        )
    }

    companion object {
        private const val TAG = "EncodingPipelineOutputTest"
    }
}