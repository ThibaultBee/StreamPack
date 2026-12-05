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
package io.github.thibaultbee.streampack.core.elements.utils

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.RENDEZVOUS
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.consumeEach

/**
 * Creates a [Channel] of [AutoCloseable] elements that closes every element it does not deliver:
 * dropped on buffer overflow, or left in the channel when it is cancelled.
 *
 * @param capacity The capacity of the channel.
 * @param onBufferOverflow The behavior when the buffer overflows.
 * @param onUndeliveredElement Called for an undelivered element, before it is closed.
 */
fun <T : AutoCloseable> closingChannel(
    capacity: Int = RENDEZVOUS,
    onBufferOverflow: BufferOverflow = BufferOverflow.SUSPEND,
    onUndeliveredElement: (T) -> Unit = {}
): Channel<T> = Channel(capacity, onBufferOverflow) { element ->
    try {
        onUndeliveredElement(element)
    } finally {
        element.close()
    }
}

/**
 * Removes and closes all the elements currently in the channel.
 */
fun <T : AutoCloseable> ReceiveChannel<T>.clear() {
    while (true) {
        val element = tryReceive().getOrNull() ?: break
        element.close()
    }
}

/**
 * Consumes each element in [action], closing it afterwards.
 */
suspend inline fun <T : AutoCloseable> ReceiveChannel<T>.useConsumeEach(action: (T) -> Unit): Unit =
    consumeEach { element -> element.use(action) }
