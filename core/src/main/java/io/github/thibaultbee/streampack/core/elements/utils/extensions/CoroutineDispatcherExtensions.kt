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
package io.github.thibaultbee.streampack.core.elements.utils.extensions

import io.github.thibaultbee.streampack.core.logger.Logger
import kotlinx.coroutines.CoroutineDispatcher
import java.io.Closeable

private const val TAG = "CoroutineDispatcherExtensions"

/**
 * Closes the dispatcher if it owns its threads. Pending tasks still run.
 *
 * Shared dispatchers such as [kotlinx.coroutines.Dispatchers.Default] throw on close: that is
 * logged and ignored.
 */
internal fun CoroutineDispatcher.close() {
    if (this !is Closeable) {
        return
    }
    runCatching { close() }
        .onFailure { Logger.w(TAG, "Can't close dispatcher $this: ${it.message}") }
}
