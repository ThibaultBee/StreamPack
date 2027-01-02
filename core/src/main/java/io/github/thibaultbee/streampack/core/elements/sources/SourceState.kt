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
package io.github.thibaultbee.streampack.core.elements.sources

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The state of an audio or video source.
 *
 * Unlike a plain streaming flag, it tells *why* a source is not delivering frames (for example,
 * another app took the camera) and whether it can recover.
 *
 * A source goes back to [Idle] when it is stopped normally. [Interrupted] and [Error] are kept
 * until the next start, so stopping the outputs after an interruption doesn't erase its reason.
 */
sealed interface SourceState {
    /**
     * Whether the source is running, even if it delivers silence (see [Reason.SILENCED]) or no
     * frames for now (see [Reason.PAUSED]).
     */
    val isStreaming: Boolean
        get() = when (this) {
            Streaming -> true
            is Interrupted -> reason == Reason.SILENCED || reason == Reason.PAUSED
            else -> false
        }

    /**
     * The source is not streaming.
     */
    data object Idle : SourceState

    /**
     * The source is starting.
     */
    data object Starting : SourceState

    /**
     * The source is streaming.
     */
    data object Streaming : SourceState

    /**
     * The source is temporarily unavailable: it may recover on its own or after a retry.
     *
     * Except for [Reason.SILENCED] and [Reason.PAUSED], the source has stopped. The state is kept
     * until the next start.
     *
     * @param reason why the source is interrupted
     */
    data class Interrupted(val reason: Reason) : SourceState

    /**
     * The source failed and won't recover without an action (another source, a permission…).
     *
     * @param throwable the cause
     */
    data class Error(val throwable: Throwable) : SourceState

    /**
     * Why a source is [Interrupted].
     */
    enum class Reason {
        /**
         * Another app uses the device (for example, a higher-priority app opened the camera).
         * Start the source again to retry.
         */
        IN_USE_BY_ANOTHER_APP,

        /**
         * The source still runs but delivers silence: another app captures the microphone or
         * the user turned off microphone access. It resumes on its own.
         */
        SILENCED,

        /**
         * No frames for now (for example, the screen is off). It resumes on its own.
         */
        PAUSED,

        /**
         * The device is disabled by a device policy.
         */
        DISABLED_BY_POLICY,

        /**
         * The user or the system revoked the capture (for example, screen capture stopped
         * from the status bar). A new capture authorization is needed.
         */
        REVOKED
    }
}

/**
 * Whether the source is stopped. A source that is still starting is not.
 */
internal val SourceState.isStopped: Boolean
    get() = !isStreaming && (this != SourceState.Starting)

/**
 * Sets [SourceState.Idle] after a normal stop. An [SourceState.Interrupted] (except silenced or paused) or
 * [SourceState.Error] state is kept, so the reason survives the pipeline stopping the input.
 */
internal fun MutableStateFlow<SourceState>.setStopped() {
    update { if (it == SourceState.Starting || it.isStreaming) SourceState.Idle else it }
}
