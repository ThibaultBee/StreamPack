/*
 * Copyright (C) 2021 Thibault B.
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
package io.github.thibaultbee.streampack.core.elements.utils

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Calls [action] at a fixed rate. It can be started again after a stop.
 *
 * Two calls never overlap. If a call is longer than [delayTime], the next one starts right after it,
 * and the missed calls are skipped.
 *
 * @param delayTime the time between the start of two calls
 * @param coroutineDispatcher the dispatcher [action] is called on
 * @param initialDelay the delay before the first call
 * @param action the action to call
 */
class CoroutineScheduler(
    private val delayTime: Duration,
    coroutineDispatcher: CoroutineDispatcher,
    private val initialDelay: Duration = delayTime,
    private val action: suspend CoroutineScope.() -> Unit
) {
    private val coroutineScope: CoroutineScope = CoroutineScope(coroutineDispatcher)
    private var job: Job? = null

    fun start() {
        if (job != null) {
            return
        }
        job = coroutineScope.launch {
            delay(initialDelay)
            var nextCall = TimeSource.Monotonic.markNow()
            while (true) {
                action()
                nextCall += delayTime
                val remainingTime = -nextCall.elapsedNow()
                if (remainingTime.isPositive()) {
                    delay(remainingTime)
                } else {
                    // Late: don't try to catch up
                    nextCall = TimeSource.Monotonic.markNow()
                    yield()
                }
            }
        }
    }

    /**
     * Stops without waiting for a call in progress.
     */
    fun stop() {
        job?.cancel()
        job = null
    }

    /**
     * Stops and returns once no call is in progress.
     */
    suspend fun stopAndJoin() {
        val previousJob = job
        job = null
        previousJob?.cancelAndJoin()
    }
}
