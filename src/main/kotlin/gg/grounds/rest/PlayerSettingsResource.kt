package gg.grounds.rest

import gg.grounds.persistence.PlayerNameRepository
import gg.grounds.settings.PlayerSettingsSnapshot
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.ServiceUnavailableException
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.sql.SQLException
import java.util.UUID
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement
import org.eclipse.microprofile.openapi.annotations.tags.Tag

@Path("/v1/players/{playerId}/settings")
@Produces(MediaType.APPLICATION_JSON)
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Player settings")
class PlayerSettingsResource(private val names: PlayerNameRepository) {
    @GET
    @Operation(summary = "Read all Player menu preferences in one database query")
    fun get(@PathParam("playerId") playerId: String): PlayerSettingsSnapshot {
        val id =
            runCatching { UUID.fromString(playerId) }.getOrNull()
                ?: throw InvalidRequestException("playerId must be a UUID")
        return try {
            names.settingsSnapshot(id)
        } catch (failure: SQLException) {
            throw ServiceUnavailableException(Response.status(503).build(), failure)
        }
    }
}
