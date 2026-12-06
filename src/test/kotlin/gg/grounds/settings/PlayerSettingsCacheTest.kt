package gg.grounds.settings

import gg.grounds.persistence.PlayerNameRepository.Setting
import gg.grounds.persistence.PlayerNameRepository.SettingRead
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayerSettingsCacheTest {
    private class MapL2 : SettingsL2 {
        val values = ConcurrentHashMap<String, String>()
        val gets = AtomicInteger()
        private val tokens = ConcurrentHashMap<String, String>()
        var beforePut: () -> CompletionStage<Unit> = { completedFuture(Unit) }
        var beforeDelete: () -> CompletionStage<Unit> = { completedFuture(Unit) }

        @Synchronized
        override fun get(key: String): SettingsL2.Operation<SettingsL2.Read> {
            gets.incrementAndGet()
            val cached =
                values[key]?.let { SettingsL2.Read.Hit(it.ifEmpty { null }) }
                    ?: SettingsL2.Read.Miss(
                        tokens.computeIfAbsent(key) { UUID.randomUUID().toString() }
                    )
            return SettingsL2.Operation(completedFuture(cached))
        }

        override fun put(
            key: String,
            value: String?,
            fillToken: String,
        ): SettingsL2.Operation<Void> =
            SettingsL2.Operation(
                beforePut().thenAccept {
                    synchronized(this) {
                        if (tokens.remove(key, fillToken)) values[key] = value ?: ""
                    }
                }
            )

        override fun delete(vararg keys: String): CompletionStage<Void> =
            beforeDelete().thenAccept {
                synchronized(this) {
                    keys.forEach { key ->
                        tokens.remove(key)
                        values.remove(key)
                    }
                }
            }
    }

    private val l2 = MapL2()
    private val cache =
        PlayerSettingsCache(true, Duration.ofMinutes(30), 100, l2, SimpleMeterRegistry())
    private val playerId: UUID = UUID.randomUUID()
    private val loads = AtomicInteger()

    @AfterEach
    fun stop() {
        cache.stop()
    }

    private fun load(value: String?): () -> SettingRead = {
        loads.incrementAndGet()
        SettingRead.Value(value)
    }

    @Test
    fun `a second read is served from memory`() {
        assertEquals("de", cache.get(Setting.LOCALE, playerId, load("de")).await())
        assertEquals("de", cache.get(Setting.LOCALE, playerId, load("en")).await())
        assertEquals(1, loads.get())
        assertEquals("de", l2.values[PlayerSettingsCache.key(Setting.LOCALE, playerId)])
    }

    @Test
    fun `none set is cached as none`() {
        assertNull(cache.get(Setting.REGION, playerId, load(null)).await())
        assertNull(cache.get(Setting.REGION, playerId, load("eu")).await())
        assertEquals(1, loads.get())
        assertEquals("", l2.values[PlayerSettingsCache.key(Setting.REGION, playerId)])
    }

    @Test
    fun `the regional level answers another runtime's miss`() {
        l2.values[PlayerSettingsCache.key(Setting.LOCALE, playerId)] = "fr"
        assertEquals("fr", cache.get(Setting.LOCALE, playerId, load("de")).await())
        assertEquals(0, loads.get())
    }

    @Test
    fun `an invalidation drops both levels and both settings`() {
        cache.get(Setting.LOCALE, playerId, load("de")).await()
        cache.get(Setting.REGION, playerId, load("eu")).await()
        cache.invalidate(playerId)
        assertEquals(emptyMap<String, String>(), l2.values)
        assertEquals("en", cache.get(Setting.LOCALE, playerId, load("en")).await())
        assertEquals(3, loads.get())
    }

    @Test
    fun `a read after invalidation does not share the old load`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old =
            cache.get(Setting.LOCALE, playerId) {
                started.countDown()
                assertTrue(release.await(10, SECONDS))
                SettingRead.Value("old")
            }
        try {
            assertTrue(started.await(5, SECONDS))
            cache.invalidate(playerId)
            assertEquals("new", cache.get(Setting.LOCALE, playerId, load("new")).await())
        } finally {
            release.countDown()
        }
        assertEquals("old", old.await())
        assertEquals("new", cache.get(Setting.LOCALE, playerId, load("later")).await())
        assertEquals("new", l2.values[PlayerSettingsCache.key(Setting.LOCALE, playerId)])
    }

    @Test
    fun `a failed read is not cached`() {
        assertNull(cache.get(Setting.LOCALE, playerId) { SettingRead.Failed }.await())
        assertEquals("de", cache.get(Setting.LOCALE, playerId, load("de")).await())
        assertEquals(1, loads.get())
    }

    @Test
    fun `one hundred concurrent reads of a cold key share one load`() {
        val release = CountDownLatch(1)
        val requests =
            concurrentReads(List(100) { playerId }) {
                loads.incrementAndGet()
                assertTrue(release.await(10, SECONDS))
                SettingRead.Value("de")
            }
        try {
            assertEquals(
                "us",
                cache.get(Setting.REGION, playerId) { SettingRead.Value("us") }.await(),
            )
            assertEquals(1, loads.get())
            assertTrue(requests.all { !it.toCompletableFuture().isDone })
        } finally {
            release.countDown()
        }
        requests.forEach { assertEquals("de", it.await()) }
        assertEquals(1, loads.get())
    }

    @Test
    fun `a full admission budget rejects a new key and preserves admitted loads`() {
        val started = AtomicInteger()
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val active = CountDownLatch(4)
        val release = CountDownLatch(1)
        val ids = List(69) { UUID.randomUUID() }
        val load = {
            started.incrementAndGet()
            peak.accumulateAndGet(running.incrementAndGet(), Math::max)
            active.countDown()
            try {
                assertTrue(release.await(10, SECONDS))
                SettingRead.Value("de")
            } finally {
                running.decrementAndGet()
            }
        }
        val requests =
            concurrentReads(ids.take(4), load) + concurrentReads(ids.subList(4, 68), load)
        val duplicateActive =
            cache.get(Setting.LOCALE, ids.first()) { error("Duplicate active load") }
        val duplicatePending =
            cache.get(Setting.LOCALE, ids[67]) { error("Duplicate pending load") }
        try {
            assertTrue(active.await(5, SECONDS))
            val rejected = cache.get(Setting.LOCALE, ids.last(), load("en"))
            assertTrue(rejected.toCompletableFuture().isCompletedExceptionally)
            assertInstanceOf(
                PlayerSettingsCache.OverloadedException::class.java,
                assertThrows(ExecutionException::class.java) { rejected.await() }.cause,
            )
            assertEquals(4, started.get())
            assertEquals(4, l2.gets.get())
            assertTrue(requests.all { !it.toCompletableFuture().isDone })
        } finally {
            release.countDown()
        }
        requests.forEach { assertEquals("de", it.await()) }
        assertEquals("de", duplicateActive.await())
        assertEquals("de", duplicatePending.await())
        assertEquals(68, started.get())
        assertEquals(68, l2.gets.get())
        assertEquals(4, peak.get())
        assertEquals("fr", cache.get(Setting.LOCALE, ids.last(), load("fr")).await())
        assertEquals(1, loads.get())
    }

    @Test
    fun `invalidation during the second level write prevents a stale fill`() {
        val started = CountDownLatch(1)
        val release = CompletableFuture<Unit>()
        l2.beforePut = {
            started.countDown()
            release
        }
        val old = cache.get(Setting.LOCALE, playerId, load("old"))
        try {
            assertTrue(started.await(5, SECONDS))
            cache.invalidate(playerId)
            l2.beforePut = { completedFuture(Unit) }
            assertEquals("new", cache.get(Setting.LOCALE, playerId, load("new")).await())
            assertFalse(old.toCompletableFuture().isDone)
        } finally {
            release.complete(Unit)
        }
        assertEquals("old", old.await())
        assertEquals("new", l2.values[PlayerSettingsCache.key(Setting.LOCALE, playerId)])
    }

    @Test
    fun `a read while invalidation is deleting the old second level value goes to the database`() {
        val key = PlayerSettingsCache.key(Setting.LOCALE, playerId)
        l2.values[key] = "old"
        val deletion = CompletableFuture<Unit>()
        l2.beforeDelete = { deletion }
        cache.invalidate(playerId)
        assertEquals("old", l2.values[key])
        assertEquals("new", cache.get(Setting.LOCALE, playerId, load("new")).await())
        deletion.complete(Unit)
        assertNull(l2.values[key])
        assertEquals("new", cache.get(Setting.LOCALE, playerId, load("later")).await())
    }

    private fun concurrentReads(
        ids: List<UUID>,
        load: () -> SettingRead,
    ): List<CompletionStage<String?>> =
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            ids.map { id ->
                    executor.submit<CompletionStage<String?>> {
                        cache.get(Setting.LOCALE, id, load)
                    }
                }
                .map { it.get(5, SECONDS) }
        }

    private fun <T> CompletionStage<T>.await(): T = toCompletableFuture().get(5, SECONDS)
}
