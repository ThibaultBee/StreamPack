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
package io.github.thibaultbee.streampack.core.utils

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Waits for a condition in real time, even in `runTest`: for work done by a job that may run after
 * the tested call has returned.
 *
 * It does not fail after [timeout]: assert the expected result afterwards.
 */
suspend fun waitUntil(timeout: Duration = 5.seconds, condition: () -> Boolean) {
    withContext(Dispatchers.Default) {
        withTimeoutOrNull(timeout) {
            while (!condition()) {
                delay(10.milliseconds)
            }
        }
    }
}
