package gg.grounds.rest

import gg.grounds.persistence.PlayerNameRepository
import gg.grounds.persistence.PlayerNameRepository.Setting
import gg.grounds.persistence.PlayerNameRepository.SettingRead
import gg.grounds.persistence.PlayerSessionRepository
import gg.grounds.persistence.PlayerSessionRepository.CountPlayersByProxyResult
import gg.grounds.persistence.PlayerSessionRepository.CountPlayersByServerResult
import gg.grounds.persistence.PlayerSessionRepository.ProxyPlayerCount
import gg.grounds.persistence.PlayerSessionRepository.ServerPlayerCount
import io.quarkus.test.InjectMock
import io.quarkus.test.junit.QuarkusTest
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import java.util.UUID
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.hasSize
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.reset
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Names, counts, locale and region — everything that outlives or aggregates over a single session.
 */
@QuarkusTest
class PlayerDirectoryResourceTest {

    @InjectMock lateinit var repository: PlayerSessionRepository

    @InjectMock lateinit var nameRepository: PlayerNameRepository

    private val playerId = UUID.randomUUID()

    @BeforeEach
    fun resetMocks() {
        reset(repository, nameRepository)
    }

    @Test
    fun `looking up ids returns the names that are known`() {
        whenever(nameRepository.findNames(setOf(playerId))).thenReturn(mapOf(playerId to "Notch"))

        given()
            .get("/v1/players/names?playerId=$playerId")
            .then()
            .statusCode(200)
            .body("names['$playerId']", equalTo("Notch"))
    }

    @Test
    fun `an unknown id is absent rather than a placeholder`() {
        whenever(nameRepository.findNames(any())).thenReturn(emptyMap())

        given()
            .get("/v1/players/names?playerId=$playerId")
            .then()
            .statusCode(200)
            .body("names", equalTo(emptyMap<String, String>()))
    }

    @Test
    fun `malformed ids are dropped, and a batch of only those never hits the store`() {
        given()
            .get("/v1/players/names?playerId=not-a-uuid")
            .then()
            .statusCode(200)
            .body("names", equalTo(emptyMap<String, String>()))

        verify(nameRepository, org.mockito.kotlin.never()).findNames(any())
    }

    @Test
    fun `suggestions prefix-search the online players`() {
        whenever(repository.suggestNames(eq("no"), any())).thenReturn(listOf("Notch", "Nobody"))

        given()
            .get("/v1/players/names/suggestions?prefix=no")
            .then()
            .statusCode(200)
            .body("playerNames", contains("Notch", "Nobody"))
    }

    @Test
    fun `a blank prefix returns nothing rather than everyone`() {
        given()
            .get("/v1/players/names/suggestions")
            .then()
            .statusCode(200)
            .body("playerNames", hasSize<String>(0))

        verify(repository, org.mockito.kotlin.never()).suggestNames(any(), any())
    }

    @Test
    fun `a caller-supplied limit is clamped to the server's cap`() {
        whenever(repository.suggestNames(eq("no"), eq(25))).thenReturn(emptyList())

        given().get("/v1/players/names/suggestions?prefix=no&limit=1000").then().statusCode(200)

        verify(repository).suggestNames("no", 25)
    }

    @Test
    fun `server counts list only occupied servers`() {
        whenever(repository.countPlayersByServer())
            .thenReturn(
                CountPlayersByServerResult.Counted(listOf(ServerPlayerCount("lobby-1", 3)), 5)
            )

        given()
            .get("/v1/players/counts/servers")
            .then()
            .statusCode(200)
            .body("total", equalTo(5))
            .body("servers[0].serverName", equalTo("lobby-1"))
            .body("servers[0].players", equalTo(3))
    }

    @Test
    fun `an unreadable store is 503 rather than a count of zero`() {
        whenever(repository.countPlayersByServer()).thenReturn(CountPlayersByServerResult.Error)

        given()
            .get("/v1/players/counts/servers")
            .then()
            .statusCode(503)
            .body("code", equalTo("store_unavailable"))
    }

    @Test
    fun `proxy counts carry the region and total to the sum of the proxies`() {
        whenever(repository.countPlayersByProxy())
            .thenReturn(
                CountPlayersByProxyResult.Counted(
                    listOf(ProxyPlayerCount("velocity-1", "nl-ams1", 4)),
                    4,
                )
            )

        given()
            .get("/v1/players/counts/proxies")
            .then()
            .statusCode(200)
            .body("total", equalTo(4))
            .body("proxies[0].proxyId", equalTo("velocity-1"))
            .body("proxies[0].region", equalTo("nl-ams1"))
    }

    @Test
    fun `an unset locale reads as null rather than 404`() {
        whenever(nameRepository.readSetting(playerId, Setting.LOCALE))
            .thenReturn(SettingRead.Value(null))

        given()
            .get("/v1/players/$playerId/locale")
            .then()
            .statusCode(200)
            .body("locale", nullValue())
    }

    @Test
    fun `storing a locale writes it against the durable player row`() {
        whenever(nameRepository.setLocale(playerId, "de-DE")).thenReturn(true)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("locale" to "de-DE"))
            .put("/v1/players/$playerId/locale")
            .then()
            .statusCode(204)
    }

    @Test
    fun `a blank locale clears the preference`() {
        whenever(nameRepository.setLocale(playerId, null)).thenReturn(true)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("locale" to "  "))
            .put("/v1/players/$playerId/locale")
            .then()
            .statusCode(204)

        verify(nameRepository).setLocale(playerId, null)
    }

    @Test
    fun `a locale for a player this service has never seen is 404`() {
        whenever(nameRepository.setLocale(playerId, "de")).thenReturn(false)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("locale" to "de"))
            .put("/v1/players/$playerId/locale")
            .then()
            .statusCode(404)
    }

    @Test
    fun `a malformed id in the path is a bad request, not a miss`() {
        given().get("/v1/players/not-a-uuid/locale").then().statusCode(400)
    }

    @Test
    fun `an unset region reads as null rather than 404`() {
        whenever(nameRepository.readSetting(playerId, Setting.REGION))
            .thenReturn(SettingRead.Value(null))

        given()
            .get("/v1/players/$playerId/region")
            .then()
            .statusCode(200)
            .body("region", nullValue())
    }

    @Test
    fun `a stored region is read back`() {
        whenever(nameRepository.readSetting(playerId, Setting.REGION))
            .thenReturn(SettingRead.Value("eu"))

        given()
            .get("/v1/players/$playerId/region")
            .then()
            .statusCode(200)
            .body("region", equalTo("eu"))
    }

    @Test
    fun `storing a region writes it against the durable player row`() {
        whenever(nameRepository.setPreferredRegion(playerId, "eu")).thenReturn(true)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("region" to "eu"))
            .put("/v1/players/$playerId/region")
            .then()
            .statusCode(204)
    }

    @Test
    fun `a blank region clears the preference`() {
        whenever(nameRepository.setPreferredRegion(playerId, null)).thenReturn(true)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("region" to "  "))
            .put("/v1/players/$playerId/region")
            .then()
            .statusCode(204)

        verify(nameRepository).setPreferredRegion(playerId, null)
    }

    @Test
    fun `a null region clears the preference`() {
        whenever(nameRepository.setPreferredRegion(playerId, null)).thenReturn(true)

        given()
            .contentType(ContentType.JSON)
            .body("""{"region":null}""")
            .put("/v1/players/$playerId/region")
            .then()
            .statusCode(204)

        verify(nameRepository).setPreferredRegion(playerId, null)
    }

    @Test
    fun `a malformed region is a bad request and never hits the store`() {
        listOf("EU", "eu west", "eu_west", "a".repeat(33)).forEach { region ->
            given()
                .contentType(ContentType.JSON)
                .body(mapOf("region" to region))
                .put("/v1/players/$playerId/region")
                .then()
                .statusCode(400)
        }

        verify(nameRepository, never()).setPreferredRegion(any(), anyOrNull())
    }

    @Test
    fun `a region for a player this service has never seen is 404`() {
        whenever(nameRepository.setPreferredRegion(playerId, "na")).thenReturn(false)

        given()
            .contentType(ContentType.JSON)
            .body(mapOf("region" to "na"))
            .put("/v1/players/$playerId/region")
            .then()
            .statusCode(404)
    }

    @Test
    fun `a malformed id in the region path is a bad request`() {
        given().get("/v1/players/not-a-uuid/region").then().statusCode(400)
    }

    @Test
    fun `playtime answers total and game time`() {
        whenever(repository.findPlaytime(eq(playerId), any()))
            .thenReturn(PlayerSessionRepository.Playtime(totalMillis = 5_000, playMillis = 2_000))

        given()
            .get("/v1/players/$playerId/playtime")
            .then()
            .statusCode(200)
            .body("totalMillis", equalTo(5_000))
            .body("playMillis", equalTo(2_000))
    }

    @Test
    fun `playtime for a malformed id is 400, and an unreadable store 503 rather than zero`() {
        given().get("/v1/players/not-a-uuid/playtime").then().statusCode(400)

        whenever(repository.findPlaytime(eq(playerId), any())).thenReturn(null)
        given()
            .get("/v1/players/$playerId/playtime")
            .then()
            .statusCode(503)
            .body("code", equalTo("store_unavailable"))
    }

    @Test
    fun `the online count asks the store only for well-formed ids`() {
        val friend = UUID.randomUUID()
        whenever(repository.countOnline(setOf(playerId, friend))).thenReturn(1)

        given()
            .contentType(ContentType.JSON)
            .body("""{"playerIds":["$playerId","$friend","not-a-uuid"]}""")
            .post("/v1/players/counts/online")
            .then()
            .statusCode(200)
            .body("online", equalTo(1))
    }

    @Test
    fun `an online count of nobody never hits the store`() {
        given()
            .contentType(ContentType.JSON)
            .body("""{"playerIds":[]}""")
            .post("/v1/players/counts/online")
            .then()
            .statusCode(200)
            .body("online", equalTo(0))

        verify(repository, never()).countOnline(any())
    }
}
