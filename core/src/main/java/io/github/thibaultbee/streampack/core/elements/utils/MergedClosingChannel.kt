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
package io.github.thibaultbee.streampack.core.elements.utils

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel.Factory.RENDEZVOUS
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.selectUnbiased

/**
 * Two inputs, each with its own capacity and overflow behavior, merged into one output.
 *
 * Each input is a [closingChannel]: an element dropped from one input never makes room in, or is
 * dropped from, the other. Elements are received from whichever input has one, without bias, so
 * each input keeps its order.
 *
 * It supports a single consumer.
 *
 * @param T The type of the elements.
 * @param firstCapacity The capacity of [firstInput].
 * @param secondCapacity The capacity of [secondInput].
 * @param onBufferOverflow The behavior when an input overflows.
 * @param onUndeliveredElement Called for an undelivered element, before it is closed.
 */
class MergedClosingChannel<T : AutoCloseable>(
    firstCapacity: Int = RENDEZVOUS,
    secondCapacity: Int = RENDEZVOUS,
    onBufferOverflow: BufferOverflow = BufferOverflow.SUSPEND,
    onUndeliveredElement: (T) -> Unit = {}
) {
    /**
     * The first input.
     */
    val firstInput: SendChannel<T>
        field = closingChannel(firstCapacity, onBufferOverflow, onUndeliveredElement)

    /**
     * The second input.
     */
    val secondInput: SendChannel<T>
        field = closingChannel(secondCapacity, onBufferOverflow, onUndeliveredElement)

    // Only accessed by the single consumer
    private var isFirstClosed = false
    private var isSecondClosed = false

    /**
     * Receives an element from whichever input has one.
     *
     * When an input is closed, it receives from the other one.
     *
     * @return the element, or null when both inputs are closed
     */
    suspend fun receiveOrNull(): T? {
        while (!(isFirstClosed && isSecondClosed)) {
            val element = selectUnbiased<T?> {
                // A closed input is not selected again: it would always be ready
                if (!isFirstClosed) {
                    firstInput.onReceiveCatching { result ->
                        if (result.isClosed) {
                            isFirstClosed = true
                        }
                        result.getOrNull()
                    }
                }
                if (!isSecondClosed) {
                    secondInput.onReceiveCatching { result ->
                        if (result.isClosed) {
                            isSecondClosed = true
                        }
                        result.getOrNull()
                    }
                }
            }
            if (element != null) {
                return element
            }
        }
        return null
    }

    /**
     * Consumes each element in [action], closing it afterwards, until both inputs are closed.
     */
    suspend inline fun useConsumeEach(action: (T) -> Unit) {
        while (true) {
            val element = receiveOrNull() ?: return
            element.use(action)
        }
    }

    /**
     * Removes and closes all the elements currently in both inputs.
     */
    fun clear() {
        firstInput.clear()
        secondInput.clear()
    }

    /**
     * Closes both inputs. The elements already sent are still received.
     */
    fun close() {
        firstInput.close()
        secondInput.close()
    }

    /**
     * Cancels both inputs. The elements left are closed.
     */
    fun cancel() {
        firstInput.cancel()
        secondInput.cancel()
    }
}
