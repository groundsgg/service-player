package gg.grounds.settings

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import gg.grounds.persistence.PlayerNameRepository.Setting
import gg.grounds.persistence.PlayerNameRepository.SettingRead
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.eclipse.microprofile.config.inject.ConfigProperty

/**
 * A player's locale and preferred region, cached in this process (L1) and the region's Valkey (L2).
 * A miss shares one load per setting/player and generation, including when caching is disabled. The
 * budget covers each load until its Valkey commands and JDBC read have completed.
 */
@ApplicationScoped
class PlayerSettingsCache
@Inject
constructor(
    @param:ConfigProperty(name = "grounds.player.settings-cache.enabled") val enabled: Boolean,
    @param:ConfigProperty(name = "grounds.player.settings-cache.ttl") ttl: Duration,
    @param:ConfigProperty(name = "grounds.player.settings-cache.max-entries") maxEntries: Long,
    private val l2: SettingsL2,
    private val registry: MeterRegistry,
    @param:ConfigProperty(
        name = "grounds.player.settings-cache.max-active-loads",
        defaultValue = "$ACTIVE_LOAD_LIMIT",
    )
    private val maxActiveLoads: Int = ACTIVE_LOAD_LIMIT,
    @param:ConfigProperty(
        name = "grounds.player.settings-cache.max-pending-loads",
        defaultValue = "$PENDING_LOAD_LIMIT",
    )
    private val maxPendingLoads: Int = PENDING_LOAD_LIMIT,
) {
    private val l1: Cache<String, Optional<String>> =
        Caffeine.newBuilder().expireAfterWrite(ttl).maximumSize(maxEntries).build()

    private val lock = Any()
    private val loads = HashMap<String, Load>()
    private val pending = ArrayDeque<Load>()
    private val invalidating = HashMap<UUID, Int>()
    private var active = 0

    init {
        require(maxActiveLoads in 1..ACTIVE_LOAD_LIMIT) {
            "Settings active load budget must be between 1 and $ACTIVE_LOAD_LIMIT"
        }
        require(maxPendingLoads in 0..PENDING_LOAD_LIMIT) {
            "Settings pending load budget must be between 0 and $PENDING_LOAD_LIMIT"
        }
    }

    private val jdbc =
        ThreadPoolExecutor(
            maxActiveLoads,
            maxActiveLoads,
            0,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(maxActiveLoads),
            Thread.ofPlatform().daemon().name("player-settings-jdbc-", 0).factory(),
        )

    fun get(setting: Setting, playerId: UUID, load: () -> SettingRead): CompletionStage<String?> {
        val key = key(setting, playerId)
        val job: Load
        synchronized(lock) {
            l1.getIfPresent(key)?.let { cached ->
                count(setting, "l1")
                return CompletableFuture.completedFuture(cached.orElse(null))
            }
            loads[key]?.let { existing ->
                return existing.result.minimalCompletionStage()
            }
            if (active == maxActiveLoads && pending.size == maxPendingLoads) {
                count(setting, "overloaded")
                return CompletableFuture.failedFuture(OverloadedException())
            }
            job = Load(key, setting, playerId, load)
            loads[key] = job
            if (active == maxActiveLoads) {
                pending.addLast(job)
                return job.result.minimalCompletionStage()
            }
            active++
        }
        start(job)
        return job.result.minimalCompletionStage()
    }

    private fun start(job: Load) {
        val readL2 =
            synchronized(lock) { enabled && job.playerId !in invalidating && isCurrent(job) }
        val read =
            try {
                val cached =
                    if (readL2) job.track(l2.get(job.key))
                    else CompletableFuture.completedFuture(SettingsL2.Read.Miss())
                cached.thenCompose { result ->
                    when (result) {
                        is SettingsL2.Read.Hit -> {
                            fillLocal(job, result.value)
                            count(job.setting, "l2")
                            CompletableFuture.completedFuture(result.value)
                        }
                        is SettingsL2.Read.Miss -> loadAuthoritative(job, result.fillToken)
                    }
                }
            } catch (error: Exception) {
                CompletableFuture.failedFuture(error)
            }
        read.whenComplete { value, error ->
            synchronized(lock) { loads.remove(job.key, job) }
            job.transportCompletion.whenComplete { _, _ -> retire() }
            if (error == null) job.result.complete(value)
            else job.result.completeExceptionally(error)
        }
    }

    private fun retire() {
        val next =
            synchronized(lock) {
                pending.removeFirstOrNull().also { if (it == null) active-- }
            }
        if (next != null) start(next)
    }

    private fun loadAuthoritative(job: Load, fillToken: String?): CompletionStage<String?> =
        CompletableFuture.supplyAsync(job.load, jdbc).thenCompose { read ->
            when (read) {
                is SettingRead.Value -> {
                    val filled = fillLocal(job, read.value)
                    count(job.setting, "db")
                    if (filled && fillToken != null)
                        job.track(l2.put(job.key, read.value, fillToken)).thenApply { read.value }
                    else CompletableFuture.completedFuture(read.value)
                }
                SettingRead.Failed -> {
                    count(job.setting, "failed")
                    CompletableFuture.completedFuture(null)
                }
            }
        }

    private fun fillLocal(job: Load, value: String?): Boolean =
        synchronized(lock) {
            if (!enabled || !isCurrent(job)) return@synchronized false
            l1.put(job.key, Optional.ofNullable(value))
            true
        }

    private fun isCurrent(job: Load): Boolean = loads[job.key] === job

    /** Drops both settings and fences any old loads from filling either level. */
    fun invalidate(playerId: UUID): CompletionStage<Unit> {
        val keys = Setting.entries.map { key(it, playerId) }
        synchronized(lock) {
            l1.invalidateAll(keys)
            keys.forEach(loads::remove)
            if (enabled) invalidating.merge(playerId, 1, Int::plus)
        }
        if (enabled) {
            return l2.delete(*keys.toTypedArray()).handle { _, _ ->
                synchronized(lock) {
                    invalidating.computeIfPresent(playerId) { _, count ->
                        (count - 1).takeIf { it > 0 }
                    }
                }
                Unit
            }
        }
        return CompletableFuture.completedFuture(Unit)
    }

    private fun count(setting: Setting, result: String) {
        registry
            .counter("player.settings.cache", "setting", setting.name.lowercase(), "result", result)
            .increment()
    }

    @PreDestroy
    fun stop() {
        jdbc.shutdown()
    }

    private class Load(
        val key: String,
        val setting: Setting,
        val playerId: UUID,
        val load: () -> SettingRead,
    ) {
        val result = CompletableFuture<String?>()
        var transportCompletion: CompletableFuture<Void> = CompletableFuture.completedFuture(null)
            private set

        // Lookup and optional fill are registered in order before the response pipeline completes.
        fun <T> track(operation: SettingsL2.Operation<T>): CompletionStage<T> {
            transportCompletion =
                CompletableFuture.allOf(
                    transportCompletion,
                    operation.transportCompletion.toCompletableFuture(),
                )
            return operation.answer
        }
    }

    class OverloadedException : RuntimeException("Player settings are temporarily unavailable.")

    companion object {
        private const val ACTIVE_LOAD_LIMIT = 4
        private const val PENDING_LOAD_LIMIT = 64

        fun key(setting: Setting, playerId: UUID): String =
            when (setting) {
                Setting.LOCALE -> "player:locale:$playerId"
                Setting.REGION -> "player:region:$playerId"
            }
    }
}
