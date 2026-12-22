package app.localllm

import app.localllm.models.DownloadDecision
import app.localllm.models.NetworkPolicy
import app.localllm.settings.AppSettings
import org.junit.Assert.*
import org.junit.Test

class NetworkPolicyTest {
    @Test fun dataSaverIsOnByDefault() = assertTrue(AppSettings().dataSaver)
    @Test fun darkThemeIsDefault() = assertEquals("DARK", AppSettings().theme.name)

    @Test fun saverOnMeteredAsks() =
        assertEquals(DownloadDecision.ASK_METERED, NetworkPolicy.decide(dataSaver = true, metered = true))

    @Test fun saverOnWifiAllows() =
        assertEquals(DownloadDecision.ALLOWED, NetworkPolicy.decide(dataSaver = true, metered = false))

    @Test fun saverOffAllows() =
        assertEquals(DownloadDecision.ALLOWED, NetworkPolicy.decide(dataSaver = false, metered = true))

    @Test fun unmeteredRequiredUnlessConfirmed() {
        assertTrue(NetworkPolicy.requireUnmetered(dataSaver = true, userConfirmedMetered = false))
        assertFalse(NetworkPolicy.requireUnmetered(dataSaver = true, userConfirmedMetered = true))
        assertFalse(NetworkPolicy.requireUnmetered(dataSaver = false, userConfirmedMetered = false))
    }

    @Test fun offlineIsNotMeteredSoNothingIsAsked() {
        // Offline with the data saver on: queue for Wi-Fi only, without a question that cannot be answered yet.
        val metered = app.localllm.models.NetKind.NONE == app.localllm.models.NetKind.METERED
        assertEquals(DownloadDecision.ALLOWED, NetworkPolicy.decide(dataSaver = true, metered = metered))
        assertTrue(NetworkPolicy.requireUnmetered(dataSaver = true, userConfirmedMetered = false))
    }
}
