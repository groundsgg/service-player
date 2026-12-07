package gg.grounds.settings

import org.eclipse.microprofile.openapi.annotations.media.Schema

@Schema(name = "PlayerSettingsSnapshot", description = "The menu preferences owned by Player.")
data class PlayerSettingsSnapshot(
    @get:Schema(nullable = true, description = "Stored language tag; null follows the client.")
    val locale: String?,
    @get:Schema(nullable = true, description = "Preferred region; null chooses the nearest.")
    val region: String?,
    @get:Schema(description = "Whether the scoreboard is visible.", required = true)
    val sidebar: Boolean,
)
