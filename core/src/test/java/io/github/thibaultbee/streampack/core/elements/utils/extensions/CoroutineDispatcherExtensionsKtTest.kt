package io.github.thibaultbee.streampack.core.elements.utils.extensions

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class CoroutineDispatcherExtensionsKtTest {
    @Test
    fun `close shuts down the executor`() {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

        dispatcher.close()

        assertTrue(executor.isShutdown)
    }

    @Test
    fun `close does not throw on shared dispatchers`() {
        Dispatchers.Default.close()
        Dispatchers.IO.close()
    }
}
