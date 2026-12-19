package app.localllm.models

/** What the data saver allows for a download right now. */
enum class DownloadDecision { ALLOWED, ASK_METERED }

object NetworkPolicy {
    /**
     * Data saver ON + metered network (4G/5G, metered Wi-Fi): ask first, then
     * download. Data saver ON + unmetered Wi-Fi: download. Data saver OFF: download.
     */
    fun decide(dataSaver: Boolean, metered: Boolean): DownloadDecision =
        if (dataSaver && metered) DownloadDecision.ASK_METERED else DownloadDecision.ALLOWED

    /** Whether WorkManager must wait for an unmetered network. */
    fun requireUnmetered(dataSaver: Boolean, userConfirmedMetered: Boolean): Boolean =
        dataSaver && !userConfirmedMetered
}
