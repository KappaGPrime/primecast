package com.kappagprime.primebroadcaster

// La piattaforma dell'account (Twitch, Kick o YouTube) vista da Diretta e chat:
// stesse funzioni, la scelta la fa questo oggetto.
object PlatformApi {
    private val kick get() = Auth.loggedIn && Auth.platform == Platform.KICK
    private val yt get() = Auth.loggedIn && Auth.platform == Platform.YOUTUBE

    val hasTokens: Boolean get() = if (kick || yt) Auth.hasPlatformTokens else TwitchApi.hasTokens
    val lastError: String get() = if (kick) KickApi.lastError else if (yt) YouTubeApi.lastError else TwitchApi.lastError

    // Indirizzo completo per la diretta (bloccante); null se non c'è la chiave
    fun ingestUrl(): String? = when {
        kick -> KickApi.ingestUrl()
        yt -> YouTubeApi.ingestUrl()
        else -> TwitchApi.streamKey()?.let { Config.TWITCH_INGEST + it }
    }

    // Fine della diretta (YouTube: la trasmissione si chiude subito)
    fun endLive() {
        if (yt) YouTubeApi.endBroadcast()
    }

    fun channelInfo(): TwitchApi.ChannelInfo? = if (kick) KickApi.channelInfo() else if (yt) YouTubeApi.channelInfo() else TwitchApi.channelInfo()
    fun updateChannel(title: String?, gameId: String?): Boolean = when {
        kick -> KickApi.updateChannel(title, gameId)
        yt -> YouTubeApi.updateChannel(title, gameId)
        else -> TwitchApi.updateChannel(title, gameId)
    }
    fun searchCategories(q: String): List<TwitchApi.Category> =
        if (kick) KickApi.searchCategories(q) else if (yt) YouTubeApi.searchCategories(q) else TwitchApi.searchCategories(q)
    fun viewers(): Int? = if (kick) KickApi.viewers() else if (yt) YouTubeApi.viewers() else TwitchApi.viewers()
    fun sendChat(text: String): String? = if (kick) KickApi.sendChat(text) else if (yt) YouTubeApi.sendChat(text) else TwitchApi.sendChat(text)
}
