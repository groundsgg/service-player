package gg.grounds.settings

import gg.grounds.persistence.PlayerNameRepository.Setting
import gg.grounds.persistence.PlayerNameRepository.SettingRead
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.quarkus.redis.datasource.ReactiveRedisDataSource
import io.smallrye.mutiny.Uni
import io.vertx.mutiny.redis.client.Response
import io.vertx.redis.client.impl.types.MultiType
import io.vertx.redis.client.impl.types.SimpleStringType
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeUnit.DAYS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class SettingsL2DeadlineTest {
    private val deadlines = ControlledDeadlines()
    private val redis = mock<ReactiveRedisDataSource>()
    private val commands = LinkedBlockingQueue<CompletableFuture<Response>>()
    private val l2 = newL2(Duration.ofMillis(100))
    private val cache = newCache(l2, maxActiveLoads = 1, maxPendingLoads = 1)

    private fun newL2(timeout: Duration) =
        ValkeySettingsL2(
            redis,
            Duration.ofMinutes(30),
            timeout,
            nanoTime = { 0 },
            deadlineExecutor = deadlines,
        )

    private fun newCache(l2: SettingsL2, maxActiveLoads: Int, maxPendingLoads: Int) =
        PlayerSettingsCache(
            true,
            Duration.ofMinutes(30),
            100,
            l2,
            SimpleMeterRegistry(),
            maxActiveLoads = maxActiveLoads,
            maxPendingLoads = maxPendingLoads,
        )

    @BeforeEach
    fun prepare() {
        whenever(redis.execute(eq("EVAL"), anyVararg())).thenAnswer {
            val command = CompletableFuture<Response>()
            commands.add(command)
            // Canceling the subscription cannot retract an already-sent command.
            Uni.createFrom().completionStage { command.copy() }
        }
    }

    @AfterEach
    fun stop() {
        cache.stop()
        deadlines.shutdownNow()
    }

    @Test
    fun `a timed out lookup keeps its slot after the JDBC fallback answers`() {
        val firstLoads = AtomicInteger()
        val first =
            cache.get(Setting.LOCALE, UUID.randomUUID()) {
                firstLoads.incrementAndGet()
                SettingRead.Value("de")
            }
        val transport = takeCommand()

        verifySlotSurvivesDeadline(first, transport) {
            transport.completeExceptionally(IllegalStateException("Connection closed"))
        }
        assertEquals(1, firstLoads.get())
    }

    @Test
    fun `a timed out fill keeps its slot after the setting is returned`() {
        val first = cache.get(Setting.LOCALE, UUID.randomUUID()) { SettingRead.Value("de") }
        takeCommand().complete(missWithFillToken())
        val fill = takeCommand()

        verifySlotSurvivesDeadline(first, fill) {
            fill.complete(Response.newInstance(SimpleStringType.OK))
        }
    }

    @Test
    fun `a failed fallback can retry the same key before its Valkey command settles`() {
        val retryCache = newCache(l2, maxActiveLoads = 2, maxPendingLoads = 0)
        val playerId = UUID.randomUUID()
        val jdbcRetries = AtomicInteger()
        val first = retryCache.get(Setting.LOCALE, playerId) { SettingRead.Failed }
        val transport = takeCommand()
        try {
            val coalesced =
                retryCache.get(Setting.LOCALE, playerId) { error("Duplicate JDBC read") }
            deadlines.expireNext()
            assertNull(first.await())
            assertNull(coalesced.await())

            val retry =
                retryCache.get(Setting.LOCALE, playerId) {
                    jdbcRetries.incrementAndGet()
                    SettingRead.Value("fr")
                }
            assertEquals("fr", retry.await())
            assertEquals(1, jdbcRetries.get())
            assertFalse(transport.isDone)
        } finally {
            transport.complete(Response.newInstance(SimpleStringType.OK))
            retryCache.stop()
        }
    }

    @ParameterizedTest
    @ValueSource(longs = [0, -1])
    fun `invalid timeout configuration sends no Valkey command`(timeoutMillis: Long) {
        val failure =
            assertThrows(IllegalArgumentException::class.java) {
                newL2(Duration.ofMillis(timeoutMillis))
            }
        assertEquals(
            "grounds.player.settings-cache.valkey-timeout must be greater than zero",
            failure.message,
        )
        verifyNoInteractions(redis)
    }

    @Test
    fun `a timeout outside the scheduler range sends no Valkey command`() {
        val failure =
            assertThrows(IllegalArgumentException::class.java) {
                newL2(Duration.ofSeconds(Long.MAX_VALUE))
            }
        assertEquals(
            "grounds.player.settings-cache.valkey-timeout exceeds the scheduler's millisecond range",
            failure.message,
        )
        verifyNoInteractions(redis)
    }

    private fun verifySlotSurvivesDeadline(
        first: CompletionStage<String?>,
        transport: CompletableFuture<Response>,
        closeTransport: () -> Unit,
    ) {
        val nextLoads = AtomicInteger()
        val next =
            cache.get(Setting.REGION, UUID.randomUUID()) {
                nextLoads.incrementAndGet()
                SettingRead.Value("eu")
            }
        try {
            deadlines.expireNext()
            assertEquals("de", first.await())
            assertFalse(transport.isDone)
            val rejected = cache.get(Setting.LOCALE, UUID.randomUUID()) { SettingRead.Value("fr") }
            assertInstanceOf(
                PlayerSettingsCache.OverloadedException::class.java,
                assertThrows(ExecutionException::class.java) { rejected.await() }.cause,
            )
            assertEquals(0, nextLoads.get())
        } finally {
            closeTransport()
        }
        assertEquals(0, commands.size, "No new Redis command while the circuit is paused")
        assertEquals("eu", next.await())
        assertEquals(1, nextLoads.get())
    }

    private fun takeCommand() =
        checkNotNull(commands.poll(5, SECONDS)) { "Redis did not receive a command" }

    private fun missWithFillToken(): Response {
        val reply = MultiType.create(2, false)
        reply.add(SimpleStringType.create("miss"))
        reply.add(SimpleStringType.create("fill-token"))
        return Response.newInstance(reply)
    }

    private fun <T> CompletionStage<T>.await(): T = toCompletableFuture().get(5, SECONDS)

    private class ControlledDeadlines : ScheduledThreadPoolExecutor(1) {
        private val timers = LinkedBlockingQueue<() -> Boolean>()

        override fun schedule(task: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            val scheduled = super.schedule(task, 1, DAYS)
            timers.add {
                if (!scheduled.cancel(false)) false
                else {
                    task.run()
                    true
                }
            }
            return scheduled
        }

        fun expireNext() {
            do {
                val expire = checkNotNull(timers.poll(5, SECONDS)) { "No active deadline" }
            } while (!expire())
        }
    }
}
