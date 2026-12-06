package gg.grounds.settings

import io.quarkus.redis.datasource.ReactiveRedisDataSource
import io.quarkus.runtime.Startup
import io.smallrye.mutiny.Uni
import io.smallrye.mutiny.infrastructure.Infrastructure
import io.vertx.mutiny.redis.client.Response
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import jakarta.enterprise.inject.Produces
import jakarta.inject.Inject
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicReference
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.logging.Logger

/**
 * The regional second level of the settings cache. Failures read as misses and writes are best
 * effort. A miss may carry a token that allows a fill until an invalidation removes it.
 */
interface SettingsL2 {
    sealed interface Read {
        /** A cached answer; null is a cached "none set". */
        data class Hit(val value: String?) : Read

        data class Miss(val fillToken: String? = null) : Read
    }

    /** The optional answer can finish before the client reports the command's completion. */
    class Operation<T>(
        val answer: CompletionStage<T>,
        val transportCompletion: CompletionStage<*> = answer,
    )

    fun get(key: String): Operation<Read>

    fun put(key: String, value: String?, fillToken: String): Operation<Void>

    fun delete(vararg keys: String): CompletionStage<Void>
}

object DisabledSettingsL2 : SettingsL2 {
    override fun get(key: String): SettingsL2.Operation<SettingsL2.Read> =
        SettingsL2.Operation(completedFuture(SettingsL2.Read.Miss()))

    override fun put(key: String, value: String?, fillToken: String): SettingsL2.Operation<Void> =
        SettingsL2.Operation(completedFuture<Void>(null))

    override fun delete(vararg keys: String): CompletionStage<Void> = completedFuture(null)
}

/**
 * Valkey operations are asynchronous. After a failure, reads are skipped for [OPEN_DURATION].
 * Deletes are still sent while reads are paused. The cached value keeps its existing encoding; the
 * separate fill token key lets an atomic fill detect an invalidation on any runtime in the region.
 */
class ValkeySettingsL2(
    private val redis: ReactiveRedisDataSource,
    ttl: Duration,
    private val timeout: Duration,
    private val nanoTime: () -> Long = System::nanoTime,
    private val deadlineExecutor: ScheduledExecutorService = Infrastructure.getDefaultWorkerPool(),
) : SettingsL2 {
    private val pause = AtomicReference<Pause?>()
    private val ttlMillis = ttl.toMillis().toString()

    init {
        require(!timeout.isZero && !timeout.isNegative) {
            "grounds.player.settings-cache.valkey-timeout must be greater than zero"
        }
        // Mutiny converts the configured duration to milliseconds when it starts the timer.
        try {
            timeout.toMillis()
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException(
                "grounds.player.settings-cache.valkey-timeout exceeds the scheduler's millisecond range",
                error,
            )
        }
    }

    override fun get(key: String): SettingsL2.Operation<SettingsL2.Read> {
        if (isOpen()) return SettingsL2.Operation(completedFuture(SettingsL2.Read.Miss()))
        val lookup =
            loadCommand(
                "get",
                "EVAL",
                READ_OR_CREATE_TOKEN,
                "2",
                key,
                tokenKey(key),
                UUID.randomUUID().toString(),
                ttlMillis,
            )
        val answer =
            lookup.answer.thenApply<SettingsL2.Read> { reply ->
                when (reply?.get(0)?.toString()) {
                    "hit" -> SettingsL2.Read.Hit(reply.get(1).toString().ifEmpty { null })
                    "miss" -> SettingsL2.Read.Miss(reply.get(1).toString())
                    else -> SettingsL2.Read.Miss()
                }
            }
        return SettingsL2.Operation(answer, lookup.transportCompletion)
    }

    override fun put(key: String, value: String?, fillToken: String): SettingsL2.Operation<Void> {
        val fill =
            loadCommand(
                "put",
                "EVAL",
                FILL,
                "2",
                key,
                tokenKey(key),
                fillToken,
                ttlMillis,
                value ?: "",
            )
        return SettingsL2.Operation(fill.answer.thenAccept {}, fill.transportCompletion)
    }

    override fun delete(vararg keys: String): CompletionStage<Void> =
        withDeadline("delete", send("DEL", *keys, *keys.map(::tokenKey).toTypedArray()))
            .replaceWithVoid()
            .subscribeAsCompletionStage()

    private fun loadCommand(
        operation: String,
        command: String,
        vararg args: String,
    ): SettingsL2.Operation<Response?> {
        val transport = send(command, *args).subscribeAsCompletionStage()
        // A caller deadline can cancel its copy without canceling the subscription that observes
        // the driver reply or failure for this already-started command.
        val response =
            withDeadline(operation, Uni.createFrom().completionStage { transport.copy() })
                .subscribeAsCompletionStage()
        return SettingsL2.Operation(response, transport)
    }

    private fun send(command: String, vararg args: String): Uni<Response?> =
        Uni.createFrom().deferred { redis.execute(command, *args) }

    private fun <T> withDeadline(operation: String, request: Uni<T>): Uni<T> =
        request
            .ifNoItem()
            .after(timeout)
            .on(deadlineExecutor)
            .fail()
            .onFailure()
            .invoke { _ -> trip(operation) }
            .onFailure()
            .recoverWithNull()

    private fun tokenKey(key: String) = "$key:fill-token"

    private fun isOpen(): Boolean {
        val currentPause = pause.get() ?: return false
        if (nanoTime() - currentPause.untilNanos < 0) return true
        pause.compareAndSet(currentPause, null)
        return false
    }

    private fun trip(operation: String) {
        if (pause.getAndSet(Pause(nanoTime() + OPEN_DURATION.toNanos())) == null) {
            LOG.warnf(
                "Player settings L2 cache skipped after failure (operation=%s, pauseSeconds=%d, reason=valkey_unavailable)",
                operation,
                OPEN_DURATION.toSeconds(),
            )
        }
    }

    private class Pause(val untilNanos: Long)

    companion object {
        val OPEN_DURATION: Duration = Duration.ofSeconds(10)
        private val LOG: Logger = Logger.getLogger(ValkeySettingsL2::class.java)

        private const val READ_OR_CREATE_TOKEN =
            """
            local value = redis.call('GET', KEYS[1])
            if value then return {'hit', value} end
            local fillToken = redis.call('GET', KEYS[2])
            if not fillToken then
                fillToken = ARGV[1]
                redis.call('PSETEX', KEYS[2], ARGV[2], fillToken)
            end
            return {'miss', fillToken}
            """

        private const val FILL =
            """
            if redis.call('GET', KEYS[2]) ~= ARGV[1] then return 0 end
            redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[3])
            return redis.call('DEL', KEYS[2])
            """
    }
}

@ApplicationScoped
class SettingsL2Producer
@Inject
constructor(
    @param:ConfigProperty(name = "grounds.player.settings-cache.enabled")
    private val enabled: Boolean,
    @param:ConfigProperty(name = "grounds.player.settings-cache.valkey-url")
    private val valkeyUrl: Optional<String>,
    @param:ConfigProperty(name = "grounds.player.settings-cache.ttl") private val ttl: Duration,
    @param:ConfigProperty(name = "grounds.player.settings-cache.valkey-timeout")
    private val timeout: Duration,
    private val redis: Instance<ReactiveRedisDataSource>,
) {
    @Produces
    @ApplicationScoped
    @Startup
    fun settingsL2(): SettingsL2 =
        if (enabled && valkeyUrl.isPresent) ValkeySettingsL2(redis.get(), ttl, timeout)
        else DisabledSettingsL2
}
