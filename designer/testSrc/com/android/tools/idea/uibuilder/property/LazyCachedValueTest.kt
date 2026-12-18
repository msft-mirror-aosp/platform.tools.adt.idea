package com.android.tools.idea.uibuilder.property

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LazyCachedValueTest {
  @Test
  fun `first invocation returns initial value`() = runBlocking {
    val valueLoaded = CompletableDeferred<Int>()
    val lazyValue =
      LazyCachedValue(
        this,
        {
          delay(100) // Simulate slow loading
          3
        },
        { valueLoaded.complete(it) },
        -1,
      )
    assertEquals(-1, lazyValue.getCachedValueOrUpdate())
    valueLoaded.await()
    assertEquals(3, lazyValue.getCachedValueOrUpdate())
    assertEquals(3, lazyValue.getCachedValueOrUpdate())
  }

  @Test
  fun `getValue triggers cache update`() = runBlocking {
    val valueLoaded = CompletableDeferred<Int>()
    val lazyValue =
      LazyCachedValue(
        this,
        {
          delay(100) // Simulate slow loading
          3
        },
        { valueLoaded.complete(it) },
        -1,
      )
    assertEquals(3, lazyValue.getValue())
    valueLoaded.await()
    assertEquals(3, lazyValue.getCachedValueOrUpdate())
  }

  @Test
  fun `concurrent getValue calls return loaded value and invoke onValueLoaded once`() = runBlocking {
    val loaderStarted = CompletableDeferred<Unit>()
    val releaseLoader = CompletableDeferred<Unit>()
    val onLoadedCount = AtomicInteger(0)
    val lazyValue =
      LazyCachedValue(
        this,
        {
          loaderStarted.complete(Unit)
          releaseLoader.await()
          3
        },
        { onLoadedCount.incrementAndGet() },
        -1,
      )
    val first = async { lazyValue.getValue() }
    loaderStarted.await()
    val second = async { lazyValue.getValue() }

    releaseLoader.complete(Unit)
    assertEquals(3, first.await())
    assertEquals(3, second.await())
    assertEquals(1, onLoadedCount.get())
  }

  @Test
  fun `setValue wins over in-flight and completed loader`() = runBlocking {
    val loaderStarted = CompletableDeferred<Unit>()
    val releaseLoader = CompletableDeferred<Unit>()
    val onLoadedCalled = CompletableDeferred<Int>()
    val lazyValue =
      LazyCachedValue<Int?>(
        this,
        {
          loaderStarted.complete(Unit)
          releaseLoader.await()
          null
        },
        { onLoadedCalled.complete(it ?: -1) },
        null,
      )
    assertEquals(null, lazyValue.getCachedValueOrUpdate())
    loaderStarted.await()

    lazyValue.setValue(42)
    assertEquals(42, lazyValue.getCachedValueOrUpdate())

    releaseLoader.complete(Unit)
    coroutineContext.job.children.forEach { it.join() }
    assertEquals(42, lazyValue.getCachedValueOrUpdate())
    assertEquals(42, lazyValue.getValue())
    assertEquals(false, onLoadedCalled.isCompleted)

    // Calling setValue after a loader already stored null still overrides it, and a cached null
    // does not re-trigger the loader.
    val nullLoaderCalls = AtomicInteger(0)
    val nullLoaded = CompletableDeferred<Unit>()
    val lazyNull =
      LazyCachedValue<Int?>(
        this,
        {
          nullLoaderCalls.incrementAndGet()
          null
        },
        { nullLoaded.complete(Unit) },
        null,
      )
    lazyNull.getCachedValueOrUpdate()
    nullLoaded.await()
    assertEquals(null, lazyNull.getCachedValueOrUpdate())
    coroutineContext.job.children.forEach { it.join() }
    assertEquals(1, nullLoaderCalls.get())
    lazyNull.setValue(7)
    assertEquals(7, lazyNull.getCachedValueOrUpdate())
  }
}
