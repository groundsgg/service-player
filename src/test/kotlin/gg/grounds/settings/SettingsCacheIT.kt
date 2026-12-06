package gg.grounds.settings

import gg.grounds.persistence.PlayerNameRepository.Setting
import gg.grounds.presence.PlayerPostgresTestResource
import gg.grounds.support.StreamInfra
import gg.grounds.support.ValkeyInfra
import io.nats.client.Nats
import io.quarkus.redis.datasource.RedisDataSource
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.common.http.TestHTTPResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.quarkus.test.junit.mockito.InjectSpy
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import jakarta.inject.Inject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit.SECONDS
import javax.sql.DataSource
import org.hamcrest.Matchers.equalTo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever

/**
 * The settings cache in a running service: real Postgres, Valkey as the regional level and NATS for
 * invalidations from other runtimes.
 */
@QuarkusTest
@TestProfile(SettingsCacheIT.Cached::class)
@QuarkusTestResource(PlayerPostgresTestResource::class)
@QuarkusTestResource(StreamInfra::class, restrictToAnnotatedClass = true)
@QuarkusTestResource(ValkeyInfra::class, restrictToAnnotatedClass = true)
class SettingsCacheIT {

    class Cached : QuarkusTestProfile {
        override fun getConfigOverrides() =
            mapOf(
                "quarkus.flyway.migrate-at-start" to "true",
                "grounds.player.settings-cache.enabled" to "true",
                "grounds.player.settings-cache.valkey-timeout" to "2s",
                "grounds.player.settings-cache.max-active-loads" to "1",
                "grounds.player.settings-cache.max-pending-loads" to "0",
            )
    }

    @Inject lateinit var dataSource: DataSource

    @Inject lateinit var redis: RedisDataSource

    @Inject lateinit var invalidations: SettingsInvalidations

    @Inject lateinit var settingsL2: SettingsL2

    @InjectSpy lateinit var settingsL2Spy: SettingsL2

    @TestHTTPResource lateinit var baseUri: URI

    @Test
    fun `a write through the API is read back at once, from the cache afterwards`() {
        val playerId = knownPlayer()
        locale(playerId).body("locale", equalTo(null))
        invalidations.ensureSubscribed()
        val deleteCompletion = CompletableFuture<Void>()
        doAnswer { invocation ->
                val completion = invocation.callRealMethod() as CompletionStage<Void>
                completion.whenComplete { _, error ->
                    if (error == null) deleteCompletion.complete(null)
                    else deleteCompletion.completeExceptionally(error)
                }
                completion
            }
            .whenever(settingsL2Spy)
            .delete(anyVararg())

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("locale" to "de"))
            .put("/v1/players/$playerId/locale")
            .then()
            .statusCode(204)
        locale(playerId).body("locale", equalTo("de"))
        // This runtime hears its own invalidation too; await its cache deletion before warming
        // L1/L2.
        deleteCompletion.get(5, SECONDS)
        locale(playerId).body("locale", equalTo("de"))

        // Changed behind the service's back: the cache keeps answering until told otherwise.
        setLocaleInDatabase(playerId, "fr")
        locale(playerId).body("locale", equalTo("de"))
        awaitValkey(PlayerSettingsCache.key(Setting.LOCALE, playerId), "de")
    }

    @Test
    fun `an invalidation from another runtime drops this runtime's copies`() {
        invalidations.ensureSubscribed()
        val playerId = knownPlayer()
        given()
            .contentType(ContentType.JSON)
            .body(mapOf("region" to "eu-central"))
            .put("/v1/players/$playerId/region")
            .then()
            .statusCode(204)
        region(playerId).body("region", equalTo("eu-central"))

        setRegionInDatabase(playerId, "us-east")
        Nats.connect(StreamInfra.natsUrl()).use {
            it.publish(SettingsInvalidations.SUBJECT_PREFIX + playerId, ByteArray(0))
            it.flush(java.time.Duration.ofSeconds(2))
        }
        awaitTrue { region(playerId).extract().path<String>("region") == "us-east" }
    }

    @Test
    fun `an unknown player reads as none and is not an error`() {
        val playerId = UUID.randomUUID()
        locale(playerId).body("locale", equalTo(null))
    }

    @Test
    fun `both preference endpoints return 503 when admission is full and recover afterwards`() {
        val blockedPlayer = UUID.randomUUID()
        val otherPlayer = UUID.randomUUID()
        val request =
            HttpRequest.newBuilder(baseUri.resolve("/v1/players/$blockedPlayer/locale"))
                .GET()
                .build()
        HttpClient.newHttpClient().use { client ->
            val pending =
                dataSource.connection.use { connection ->
                    connection.autoCommit = false
                    try {
                        connection.createStatement().use {
                            it.execute("LOCK TABLE player_names IN ACCESS EXCLUSIVE MODE")
                        }
                        val pending = client.sendAsync(request, BodyHandlers.discarding())
                        awaitTrue(::localeQueryIsBlocked)
                        for (route in listOf("locale", "region")) {
                            given()
                                .get("/v1/players/$otherPlayer/$route")
                                .then()
                                .statusCode(503)
                                .contentType("application/problem+json")
                                .body("code", equalTo("settings_overloaded"))
                        }
                        pending
                    } finally {
                        connection.rollback()
                    }
                }
            assertEquals(200, pending.get(5, SECONDS).statusCode())
        }
        locale(otherPlayer).body("locale", equalTo(null))
        region(otherPlayer).body("region", equalTo(null))
    }

    @Test
    fun `Valkey refuses an old fill after another runtime deletes the fill token`() {
        val key = PlayerSettingsCache.key(Setting.LOCALE, UUID.randomUUID())
        val old =
            assertInstanceOf(
                SettingsL2.Read.Miss::class.java,
                settingsL2.get(key).answer.toCompletableFuture().get(5, SECONDS),
            )
        settingsL2.delete(key).toCompletableFuture().get(5, SECONDS)
        val fresh =
            assertInstanceOf(
                SettingsL2.Read.Miss::class.java,
                settingsL2.get(key).answer.toCompletableFuture().get(5, SECONDS),
            )
        settingsL2
            .put(key, "new", checkNotNull(fresh.fillToken))
            .answer
            .toCompletableFuture()
            .get(5, SECONDS)
        settingsL2
            .put(key, "old", checkNotNull(old.fillToken))
            .answer
            .toCompletableFuture()
            .get(5, SECONDS)
        assertEquals("new", redis.value(String::class.java).get(key))
    }

    private fun localeQueryIsBlocked(): Boolean =
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        """
                        SELECT EXISTS (
                            SELECT 1 FROM pg_stat_activity
                            WHERE wait_event_type = 'Lock' AND query LIKE 'SELECT locale%player_names%'
                        )
                        """
                            .trimIndent()
                    )
                    .use { result ->
                        result.next()
                        result.getBoolean(1)
                    }
            }
        }

    private fun locale(playerId: UUID) =
        given().get("/v1/players/$playerId/locale").then().statusCode(200)

    private fun region(playerId: UUID) =
        given().get("/v1/players/$playerId/region").then().statusCode(200)

    private fun knownPlayer(): UUID {
        val playerId = UUID.randomUUID()
        given()
            .contentType(ContentType.JSON)
            .body(
                mapOf(
                    "playerId" to playerId.toString(),
                    "sessionId" to UUID.randomUUID().toString(),
                    "playerName" to "Cached",
                    "proxyId" to "velocity-1",
                )
            )
            .post("/v2/players/sessions")
            .then()
            .statusCode(201)
        return playerId
    }

    private fun setLocaleInDatabase(playerId: UUID, locale: String) =
        update("UPDATE player_names SET locale = ? WHERE player_id = ?", locale, playerId)

    private fun setRegionInDatabase(playerId: UUID, region: String) =
        update("UPDATE player_names SET preferred_region = ? WHERE player_id = ?", region, playerId)

    private fun update(sql: String, value: String, playerId: UUID) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use {
                it.setString(1, value)
                it.setObject(2, playerId)
                assertEquals(1, it.executeUpdate())
            }
        }
    }

    private fun awaitValkey(key: String, expected: String) = awaitTrue {
        redis.value(String::class.java).get(key) == expected
    }

    private fun awaitTrue(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not met within 5s" }
            Thread.sleep(50)
        }
    }
}
