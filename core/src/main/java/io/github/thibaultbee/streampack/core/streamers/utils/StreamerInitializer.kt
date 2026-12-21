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
package io.github.thibaultbee.streampack.core.streamers.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Runs a streamer's init block (usually, setting its sources) in the background, so that creating
 * a streamer doesn't suspend.
 *
 * The streamer creates it with its init block and calls [start] at the very end of its
 * constructor, when every property is set. It then calls [await] in each method that uses the
 * sources, so that a source the user sets later is never replaced by the init block, and
 * [cancelAndJoin] first thing in `release()`, so that the init block doesn't run after the
 * pipeline is released.
 *
 * The init block can call the streamer itself (`setCameraSource`, `setConfig`…): inside it,
 * [await] returns at once instead of waiting for the block, so it doesn't deadlock. This also holds
 * in coroutines the block starts with `withContext`, as they inherit its context.
 *
 * A failure is reported in [throwableFlow], not thrown: the streamer stays usable.
 *
 * @param coroutineScope the streamer's scope
 * @param block the init block
 */
internal class StreamerInitializer(
    coroutineScope: CoroutineScope,
    block: suspend () -> Unit
) {
    val throwableFlow: StateFlow<Throwable?>
        field = MutableStateFlow<Throwable?>(null)

    private val job = coroutineScope.launch(InitBlock(this), start = CoroutineStart.LAZY) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throwableFlow.value = t
        }
    }

    /**
     * Starts the init block. Call it at the end of the streamer's constructor.
     */
    fun start() {
        job.start()
    }

    /**
     * Waits until the init block is done (or failed). Returns at once when called from the init
     * block.
     */
    suspend fun await() {
        if (isInInitBlock()) {
            return
        }
        job.join()
    }

    /**
     * Stops the init block and waits for it to stop.
     *
     * @throws IllegalStateException if called from the init block, which would wait for itself
     */
    suspend fun cancelAndJoin() {
        check(!isInInitBlock()) { "The streamer can't be released from its init block" }
        job.cancelAndJoin()
    }

    private suspend fun isInInitBlock() = currentCoroutineContext()[InitBlock]?.owner === this

    /**
     * Marks the coroutines of an init block.
     */
    private class InitBlock(val owner: StreamerInitializer) :
        AbstractCoroutineContextElement(InitBlock) {
        companion object Key : CoroutineContext.Key<InitBlock>
    }
}
