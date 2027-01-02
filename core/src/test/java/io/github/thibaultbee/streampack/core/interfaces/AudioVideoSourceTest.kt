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

import io.github.thibaultbee.streampack.core.elements.sources.IAudioVideoSource
import io.github.thibaultbee.streampack.core.elements.sources.audio.IAudioSource
import io.github.thibaultbee.streampack.core.elements.sources.video.IVideoSource
import io.github.thibaultbee.streampack.core.pipelines.inputs.IAudioInput
import io.github.thibaultbee.streampack.core.pipelines.inputs.IVideoInput
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AudioVideoSourceTest {
    private class FakeAudioVideoStreamer : IWithAudioSource, IWithVideoSource {
        override val audioInput = mockk<IAudioInput>(relaxed = true)
        override val videoInput = mockk<IVideoInput>(relaxed = true)
    }

    @Test
    fun `setAudioVideoSource sets video then audio source`() = runTest {
        val audioFactory = mockk<IAudioSource.Factory>()
        val videoFactory = mockk<IVideoSource.Factory>()
        val audioVideoSourceFactory = object : IAudioVideoSource.Factory {
            override val audioSourceFactory = audioFactory
            override val videoSourceFactory = videoFactory
        }
        val streamer = FakeAudioVideoStreamer()

        streamer.setAudioVideoSource(audioVideoSourceFactory)

        coVerifyOrder {
            streamer.videoInput.setSource(videoFactory)
            streamer.audioInput.setSource(audioFactory)
        }
    }
}
