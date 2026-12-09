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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergedClosingChannelTest {
    private class Item(val id: Int) : AutoCloseable {
        var isClosed = false
            private set

        override fun close() {
            isClosed = true
        }
    }

    @Test
    fun receivesFromBothInputs() = runTest {
        val channel = MergedClosingChannel<Item>(4, 4)
        channel.firstInput.send(Item(1))
        channel.secondInput.send(Item(2))

        val ids = setOf(channel.receiveOrNull()!!.id, channel.receiveOrNull()!!.id)

        assertEquals(setOf(1, 2), ids)
    }

    @Test
    fun keepsOrderOfEachInput() = runTest {
        val channel = MergedClosingChannel<Item>(8, 8)
        (1..4).forEach { channel.firstInput.send(Item(it)) }
        (11..14).forEach { channel.secondInput.send(Item(it)) }
        channel.close()

        val received = mutableListOf<Int>()
        channel.useConsumeEach { received += it.id }

        assertEquals(listOf(1, 2, 3, 4), received.filter { it < 10 })
        assertEquals(listOf(11, 12, 13, 14), received.filter { it > 10 })
    }

    @Test
    fun eachInputDropsWithItsOwnCapacity() = runTest {
        val dropped = mutableListOf<Int>()
        val channel = MergedClosingChannel<Item>(
            2, 1, BufferOverflow.DROP_OLDEST, onUndeliveredElement = { dropped += it.id }
        )
        val firstItems = (1..5).map { Item(it) }
        firstItems.forEach { channel.firstInput.send(it) }
        val secondItem = Item(10)
        channel.secondInput.send(secondItem)

        // The 3 oldest of the first input are dropped and closed
        assertEquals(listOf(1, 2, 3), dropped)
        assertTrue(firstItems.take(3).all { it.isClosed })
        // The second input is not affected by the first one
        assertFalse(secondItem.isClosed)

        channel.close()
        val received = mutableListOf<Int>()
        channel.useConsumeEach { received += it.id }
        assertEquals(setOf(4, 5, 10), received.toSet())
    }

    @Test
    fun receivesFromOtherInputWhenOneIsClosed() = runTest {
        val channel = MergedClosingChannel<Item>(4, 4)
        channel.firstInput.close()
        channel.secondInput.send(Item(2))

        assertEquals(2, channel.receiveOrNull()!!.id)
    }

    @Test
    fun returnsNullWhenBothInputsAreClosed() = runTest {
        val channel = MergedClosingChannel<Item>(4, 4)
        channel.close()

        assertNull(channel.receiveOrNull())
    }

    @Test
    fun useConsumeEachClosesConsumedElements() = runTest {
        val channel = MergedClosingChannel<Item>(4, 4)
        val item = Item(1)
        channel.firstInput.send(item)
        channel.close()

        channel.useConsumeEach { assertFalse(it.isClosed) }

        assertTrue(item.isClosed)
    }

    @Test
    fun clearClosesElementsOfBothInputs() = runTest {
        val channel = MergedClosingChannel<Item>(4, 4)
        val items = listOf(Item(1), Item(2))
        channel.firstInput.send(items[0])
        channel.secondInput.send(items[1])

        channel.clear()

        assertTrue(items.all { it.isClosed })
        channel.close()
        assertNull(channel.receiveOrNull())
    }

    @Test
    fun cancelClosesElementsOfBothInputs() = runTest {
        val dropped = mutableListOf<Int>()
        val channel = MergedClosingChannel<Item>(4, 4, onUndeliveredElement = { dropped += it.id })
        val items = listOf(Item(1), Item(2))
        channel.firstInput.send(items[0])
        channel.secondInput.send(items[1])

        channel.cancel()

        assertTrue(items.all { it.isClosed })
        assertEquals(setOf(1, 2), dropped.toSet())
    }
}
