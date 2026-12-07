package gg.grounds.rest

import gg.grounds.persistence.PlayerNameRepository
import jakarta.ws.rs.ServiceUnavailableException
import java.sql.SQLException
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.*

class PlayerSettingsFailureTest {
    @Test
    fun `failed snapshots never return default preferences`() {
        val names: PlayerNameRepository = mock()
        val id = UUID.randomUUID()
        doAnswer { throw SQLException("database down") }.whenever(names).settingsSnapshot(id)
        assertThrows<ServiceUnavailableException> {
            PlayerSettingsResource(names).get(id.toString())
        }
    }
}
