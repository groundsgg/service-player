package gg.grounds.rest

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import gg.grounds.auth.WorkloadAuthenticator
import gg.grounds.presence.PlayerPostgresTestResource
import gg.grounds.time.TimeProvider
import io.micrometer.core.instrument.MeterRegistry
import io.quarkus.runtime.ExecutorRecorder
import io.quarkus.test.InjectMock
import io.quarkus.test.common.QuarkusTestResource
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager
import io.quarkus.test.common.http.TestHTTPResource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.QuarkusTestProfile
import io.quarkus.test.junit.TestProfile
import io.quarkus.test.junit.mockito.InjectSpy
import io.restassured.RestAssured
import io.restassured.config.HttpClientConfig
import io.restassured.http.ContentType
import io.restassured.response.Response
import io.vertx.core.Context
import jakarta.inject.Inject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource
import org.eclipse.microprofile.config.ConfigProvider
import org.hamcrest.Matchers.equalTo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever

class SessionReadJwks : QuarkusTestResourceLifecycleManager {
    private lateinit var server: HttpServer

    override fun start(): Map<String, String> {
        val key = RSAKeyGenerator(2048).keyID("test").generate()
        val jwks = JWKSet(key.toPublicJWK()).toString().toByteArray()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/keys") { exchange ->
            exchange.sendResponseHeaders(200, jwks.size.toLong())
            exchange.responseBody.use { it.write(jwks) }
        }
        server.start()
        val claims =
            JWTClaimsSet.Builder()
                .subject("system:serviceaccount:test:proxy")
                .audience("grounds-services")
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .build()
        val token =
            SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
        token.sign(RSASSASigner(key))
        return mapOf(
            "grounds.auth.enabled" to "true",
            "grounds.auth.jwks-url" to "http://127.0.0.1:${server.address.port}/keys",
            "grounds.auth.k8s-ca-file" to "/nonexistent-test-ca",
            "test.read-token" to token.serialize(),
        )
    }

    override fun stop() = server.stop(0)
}

class SessionReadTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides() =
        mapOf(
            "grounds.player.session-reads.capacity" to "1",
            "quarkus.thread-pool.core-threads" to "4",
            "quarkus.thread-pool.max-threads" to "4",
        )
}

@QuarkusTest
@TestProfile(SessionReadTestProfile::class)
@QuarkusTestResource(PlayerPostgresTestResource::class)
@QuarkusTestResource(SessionReadJwks::class, restrictToAnnotatedClass = true)
class SessionReadIT {
    @Inject lateinit var db: DataSource
    @Inject lateinit var metrics: MeterRegistry
    @InjectSpy lateinit var auth: WorkloadAuthenticator
    @TestHTTPResource lateinit var baseUri: URI
    private val token
        get() = ConfigProvider.getConfig().getValue("test.read-token", String::class.java)

    @InjectMock lateinit var clock: TimeProvider
    private val now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)

    @BeforeEach
    fun freezeTime() {
        whenever(clock.now()).thenReturn(now)
        doAnswer { invocation ->
                check(!Context.isOnEventLoopThread()) {
                    "Workload authentication is on the event loop"
                }
                invocation.callRealMethod()
            }
            .whenever(auth)
            .authenticate(any())
    }

    @Test
    fun `bounded batch preserves requested order and all routes apply the same lease`() {
        val exact = seed()
        val legacy = seed(session = null, proxy = "other", seen = now.minusSeconds(90))
        val stale = seed(seen = now.minusSeconds(90).minusNanos(1000))
        seed()
        val ids = listOf(legacy.id, stale.id, exact.id, legacy.id) + List(508) { UUID.randomUUID() }
        val rows =
            batch(ids)
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList<Map<String, Any?>>("sessions")
        assertEquals(listOf(legacy.json, exact.json), rows)
        val uniqueIds = listOf(exact.id) + List(511) { UUID.randomUUID() }
        assertEquals(
            listOf(exact.json),
            batch(uniqueIds)
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList<Map<String, Any?>>("sessions"),
        )
        for (row in listOf(exact, legacy)) {
            assertEquals(
                row.json,
                single(row.id).then().statusCode(200).extract().jsonPath().getMap<String, Any?>(""),
            )
            assertEquals(
                row.json,
                named(row.name.uppercase())
                    .then()
                    .statusCode(200)
                    .extract()
                    .jsonPath()
                    .getMap<String, Any?>(""),
            )
        }
        single(stale.id).then().statusCode(404).body("code", equalTo("not_found"))
        named(stale.name).then().statusCode(404).body("code", equalTo("not_found"))
        assertEquals(
            listOf(exact.json),
            batch(listOf(exact.id))
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList<Map<String, Any?>>("sessions"),
        )
    }

    @Test
    fun `a lease expiring while a read waits is not exported`() {
        val row = seed(seen = now.minusSeconds(90))
        val later = now.plusMillis(1)
        whenever(clock.now()).thenReturn(now, later)
        single(row.id).then().statusCode(404)
        whenever(clock.now()).thenReturn(now, later)
        named(row.name).then().statusCode(404)
        whenever(clock.now()).thenReturn(now, later)
        batch(listOf(row.id)).then().statusCode(200).body("sessions", equalTo(emptyList<Any>()))
    }

    @Test
    fun `an active canonical name collision cannot route to an arbitrary player`() {
        val row = seed()
        seed(name = row.name.uppercase())
        named(row.name).then().statusCode(409).body("code", equalTo("ambiguous_name"))
    }

    @Test
    fun `old canonical name never resolves from the durable name directory after handoff`() {
        val player = UUID.randomUUID()
        val source = UUID.randomUUID()
        val target = UUID.randomUUID()
        val sourceName = "Old${player.toString().take(8)}"
        val targetName = "New${player.toString().take(8)}"
        val claim =
            mapOf(
                "playerId" to player,
                "sessionId" to source,
                "playerName" to sourceName,
                "proxyId" to "one",
            )
        call().body(claim).post("/v2/players/sessions").then().statusCode(201)
        val handoff =
            call()
                .body(mapOf("sessionId" to source))
                .post("/v2/players/$player/session/transfer")
                .then()
                .statusCode(201)
                .extract()
                .path<String>("token")
        call()
            .body(
                claim +
                    mapOf(
                        "sessionId" to target,
                        "proxyId" to "two",
                        "playerName" to targetName,
                        "handoffToken" to handoff,
                    )
            )
            .post("/v2/players/sessions/transfer")
            .then()
            .statusCode(201)
        call()
            .body(mapOf("sessionId" to target, "serverName" to "lobby"))
            .put("/v2/players/$player/session/server")
            .then()
            .statusCode(204)
        named(sourceName).then().statusCode(404)
        val current =
            single(player)
                .then()
                .statusCode(200)
                .body("sessionId", equalTo(target.toString()))
                .body("proxyId", equalTo("two"))
                .body("serverName", equalTo("lobby"))
                .extract()
                .jsonPath()
                .getMap<String, Any?>("")
        assertEquals(current, named(targetName).jsonPath().getMap<String, Any?>(""))
        assertEquals(
            listOf(current),
            batch(listOf(player)).jsonPath().getList<Map<String, Any?>>("sessions"),
        )
        call()
            .queryParam("sessionId", target)
            .delete("/v2/players/$player/session")
            .then()
            .statusCode(204)
        single(player).then().statusCode(404)
        named(targetName).then().statusCode(404)
        batch(listOf(player)).then().statusCode(200).body("sessions", equalTo(emptyList<Any>()))
    }

    @Test
    fun `invalid or empty requests do not need the database and locked reads fail closed and recover`() {
        val row = seed()
        db.connection.use { blocker ->
            blocker.autoCommit = false
            try {
                blocker.createStatement().use {
                    it.execute("LOCK TABLE player_sessions IN ACCESS EXCLUSIVE MODE")
                }
                batch(emptyList())
                    .then()
                    .statusCode(200)
                    .body("sessions", equalTo(emptyList<Any>()))
                for (ids in
                    listOf(
                        List(513) { row.id.toString() },
                        listOf("1-1-1-1-1"),
                        listOf(null),
                        listOf("broken"),
                    )) {
                    batch(ids).then().statusCode(400).body("code", equalTo("invalid_request"))
                }
                for (invalidBody in listOf("{}", "{", """{"playerIds":"unexpected"}""")) {
                    call()
                        .body(invalidBody)
                        .post("/v2/players/sessions/lookup")
                        .then()
                        .statusCode(400)
                }
                call().get("/v2/players/sessions").then().statusCode(400)
                call().get("/v2/players/invalid/session").then().statusCode(400)
                for (read in
                    listOf({ single(row.id) }, { named(row.name) }, { batch(listOf(row.id)) })) {
                    val started = System.nanoTime()
                    read()
                        .then()
                        .statusCode(503)
                        .contentType(ProblemDetails.PROBLEM_JSON)
                        .body("code", equalTo("store_unavailable"))
                    assertTrue(
                        Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(5)
                    )
                }
            } finally {
                blocker.rollback()
            }
        }
        single(row.id).then().statusCode(200)
        named(row.name).then().statusCode(200)
        batch(listOf(row.id)).then().statusCode(200).body("sessions.size()", equalTo(1))
    }

    @Test
    fun `all three reads reject missing and invalid credentials`() {
        for (bearer in listOf(null, "forged")) {
            val request = RestAssured.given().contentType(ContentType.JSON)
            if (bearer != null) request.header("Authorization", "Bearer $bearer")
            request.get("/v2/players/${UUID.randomUUID()}/session").then().statusCode(401)
            request.get("/v2/players/sessions?name=Alice").then().statusCode(401)
            request
                .body("""{"playerIds":[]}""")
                .post("/v2/players/sessions/lookup")
                .then()
                .statusCode(401)
        }
    }

    @Test
    fun `a disconnected running lookup stays charged and legacy mutations can still complete`() {
        val row = seed()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val first = AtomicBoolean(true)
        whenever(clock.now()).thenAnswer {
            check(!Context.isOnEventLoopThread())
            if (first.getAndSet(false)) {
                entered.countDown()
                check(unblock.await(15, TimeUnit.SECONDS))
            }
            now
        }
        try {
            socketRequest("GET", "/v2/players/${row.id}/session").use {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
            }
            for (read in
                listOf({ single(row.id) }, { named(row.name) }, { batch(listOf(row.id)) })) {
                val started = System.nanoTime()
                read()
                    .then()
                    .statusCode(503)
                    .header("Retry-After", "1")
                    .contentType(ProblemDetails.PROBLEM_JSON)
                    .body("code", equalTo("store_unavailable"))
                assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(2))
            }
            val player = UUID.randomUUID()
            val session = UUID.randomUUID()
            call()
                .body(mapOf("playerId" to player, "sessionId" to session))
                .post("/v2/players/sessions")
                .then()
                .statusCode(201)
            call()
                .body(
                    mapOf("sessions" to listOf(mapOf("playerId" to player, "sessionId" to session)))
                )
                .post("/v2/players/sessions/heartbeats")
                .then()
                .statusCode(200)
        } finally {
            unblock.countDown()
        }
        awaitAdmitted(0)
        single(row.id).then().statusCode(200)
    }

    @Test
    fun `disconnect during a blocked JDBC statement keeps the read budget until PostgreSQL releases it`() {
        val row = seed()
        single(row.id).then().statusCode(200)
        db.connection.use { blocker ->
            blocker.autoCommit = false
            try {
                blocker.createStatement().use { sql ->
                    sql.execute("LOCK TABLE player_sessions IN ACCESS EXCLUSIVE MODE")
                    socketRequest("GET", "/v2/players/${row.id}/session").use {
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                        while (
                            !sql.executeQuery(
                                    "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE relation = 'player_sessions'::regclass AND NOT granted)"
                                )
                                .use { result ->
                                    result.next()
                                    result.getBoolean(1)
                                }
                        ) {
                            check(System.nanoTime() < deadline) {
                                "Session SELECT did not wait for the table lock"
                            }
                            Thread.sleep(5)
                        }
                    }
                    batch(emptyList()).then().statusCode(503).header("Retry-After", "1")
                }
            } finally {
                blocker.rollback()
            }
        }
        awaitAdmitted(0)
        single(row.id).then().statusCode(200)
    }

    @Test
    fun `a disconnected read queued before worker start occupies its place until the queue drains`() {
        val row = seed()
        single(row.id).then().statusCode(200)
        val occupied = CountDownLatch(4)
        val unblock = CountDownLatch(1)
        repeat(4) {
            ExecutorRecorder.getCurrent().execute {
                occupied.countDown()
                unblock.await(15, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(occupied.await(5, TimeUnit.SECONDS))
            socketRequest("GET", "/v2/players/${row.id}/session").use { awaitAdmitted(1) }
            batch(listOf(row.id)).then().statusCode(503).header("Retry-After", "1")
        } finally {
            unblock.countDown()
        }
        awaitAdmitted(0)
        single(row.id).then().statusCode(200)
    }

    @Test
    fun `an abandoned partial batch releases admission and authentication failures cannot leak it`() {
        val row = seed()
        socketRequest(
                "POST",
                "/v2/players/sessions/lookup",
                "Content-Type: application/json\r\nContent-Length: 100\r\n",
                "{",
            )
            .use {
                awaitAdmitted(1)
            }
        awaitAdmitted(0)
        RestAssured.given().get("/v2/players/${row.id}/session").then().statusCode(401)
        RestAssured.given()
            .header("Authorization", "Bearer forged")
            .get("/v2/players/${row.id}/session")
            .then()
            .statusCode(401)
        single(row.id).then().statusCode(200)
    }

    private fun socketRequest(
        method: String,
        path: String,
        headers: String = "",
        body: String = "",
    ): Socket =
        Socket(baseUri.host, baseUri.port).apply {
            getOutputStream()
                .write(
                    ("$method $path HTTP/1.1\r\nHost: ${baseUri.host}:${baseUri.port}\r\n" +
                            "Authorization: Bearer $token\r\n${headers}\r\n$body")
                        .toByteArray(Charsets.US_ASCII)
                )
        }

    private fun awaitAdmitted(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (
                metrics.find("player.sessions.read.admitted").gauge()?.value() ==
                    expected.toDouble()
            )
                return
            Thread.sleep(5)
        }
        assertEquals(
            expected.toDouble(),
            metrics.find("player.sessions.read.admitted").gauge()?.value(),
        )
    }

    private fun call() =
        RestAssured.given()
            .config(
                RestAssured.config()
                    .httpClient(
                        HttpClientConfig.httpClientConfig().setParam("http.socket.timeout", 7_000)
                    )
            )
            .header("Authorization", "Bearer $token")
            .contentType(ContentType.JSON)

    private fun single(id: UUID): Response = call().get("/v2/players/$id/session")

    private fun named(name: String): Response =
        call().queryParam("name", name).get("/v2/players/sessions")

    private fun batch(ids: List<Any?>): Response =
        call().body(mapOf("playerIds" to ids)).post("/v2/players/sessions/lookup")

    private data class Row(val id: UUID, val name: String, val json: Map<String, Any?>)

    private fun seed(
        id: UUID = UUID.randomUUID(),
        name: String = "P${id.toString().take(8)}",
        session: UUID? = UUID.randomUUID(),
        proxy: String = "source",
        seen: Instant = now,
    ): Row {
        val connected = now.minusSeconds(300)
        db.connection.use { connection ->
            connection
                .prepareStatement(
                    "INSERT INTO player_sessions (player_id, player_name, session_id, proxy_id, connected_at, last_seen_at, server_name, region) VALUES (?,?,?,?,?,?,'lobby','eu')"
                )
                .use {
                    it.setObject(1, id)
                    it.setString(2, name)
                    it.setObject(3, session)
                    it.setString(4, proxy)
                    it.setTimestamp(5, Timestamp.from(connected))
                    it.setTimestamp(6, Timestamp.from(seen))
                    it.executeUpdate()
                }
        }
        return Row(
            id,
            name,
            mapOf(
                "playerId" to id.toString(),
                "playerName" to name,
                "sessionId" to session?.toString(),
                "proxyId" to proxy,
                "serverName" to "lobby",
                "region" to "eu",
                "connectedAt" to connected.toString(),
            ),
        )
    }
}
