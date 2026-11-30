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
package io.github.thibaultbee.streampack.core.elements.encoders.mediacodec

import android.media.MediaCodec
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import kotlinx.coroutines.CoroutineDispatcher

/**
 * Hides the [MediaCodec.Callback] threading differences between API levels.
 *
 * [setCallback] and [outputDispatcher] both use the threads of [dispatchers].
 *
 * @param dispatchers the [MediaCodecEncoderDispatchers] that provide the threads
 */
internal class MediaCodecCallbackThreading(private val dispatchers: MediaCodecEncoderDispatchers) {
    /**
     * Sets the [MediaCodec.Callback] of [mediaCodec].
     *
     * - API 23+: [callback] is called on [MediaCodecEncoderDispatchers.callbackHandler].
     * - Before: [callback] is called on the looper of the thread that created [mediaCodec], or on
     * the main looper if that thread has none.
     *
     * @param mediaCodec the [MediaCodec] to set the callback on
     * @param callback the [MediaCodec.Callback]
     */
    fun setCallback(
        mediaCodec: MediaCodec,
        callback: MediaCodec.Callback
    ) {
        if (isCallbackHandlerSupported) {
            mediaCodec.setCallback(callback, dispatchers.callbackHandler)
        } else {
            mediaCodec.setCallback(callback)
        }
    }

    /**
     * Where [MediaCodec.Callback.onOutputBufferAvailable] must be processed.
     *
     * - API 23+: [MediaCodecEncoderDispatchers.callbackDispatcher], so the output is processed in
     * place on the callback thread, without changing thread.
     * - Before: [MediaCodecEncoderDispatchers.outputDispatcher], to move off the codec's looper.
     */
    val outputDispatcher: CoroutineDispatcher
        get() = if (isCallbackHandlerSupported) {
            dispatchers.callbackDispatcher
        } else {
            dispatchers.outputDispatcher
        }

    companion object {
        @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.M)
        private val isCallbackHandlerSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    }
}
