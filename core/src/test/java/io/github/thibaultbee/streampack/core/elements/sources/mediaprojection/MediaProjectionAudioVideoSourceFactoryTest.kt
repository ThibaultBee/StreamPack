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
package io.github.thibaultbee.streampack.core.elements.sources.mediaprojection

import android.media.projection.MediaProjection
import io.mockk.mockk
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProjectionAudioVideoSourceFactoryTest {
    private val mediaProjection = mockk<MediaProjection>()

    @Test
    fun `halves are media projection factories`() {
        val factory = MediaProjectionAudioVideoSourceFactory(mediaProjection, effects = emptySet())

        assertTrue(factory.audioSourceFactory is MediaProjectionAudioSourceFactory)
        assertTrue(factory.videoSourceFactory is MediaProjectionVideoSourceFactory)
    }

    @Test
    fun `halves are stable instances`() {
        val factory = MediaProjectionAudioVideoSourceFactory(mediaProjection, effects = emptySet())

        assertSame(factory.audioSourceFactory, factory.audioSourceFactory)
        assertSame(factory.videoSourceFactory, factory.videoSourceFactory)
    }
}
