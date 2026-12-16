package com.kappagprime.primebroadcaster

// La piattaforma dell'account (Twitch o Kick; YouTube nel prossimo passo) vista da Diretta e chat:
// stesse funzioni, la scelta la fa questo oggetto.
object PlatformApi {
    private val kick get() = Auth.loggedIn && Auth.platform == Platform.KICK

    val hasTokens: Boolean get() = if (kick) Auth.hasPlatformTokens else TwitchApi.hasTokens
    val lastError: String get() = if (kick) KickApi.lastError else TwitchApi.lastError

    // Indirizzo completo per la diretta (bloccante); null se non c'è la chiave
    fun ingestUrl(): String? = if (kick) KickApi.ingestUrl() else TwitchApi.streamKey()?.let { Config.TWITCH_INGEST + it }

    fun channelInfo(): TwitchApi.ChannelInfo? = if (kick) KickApi.channelInfo() else TwitchApi.channelInfo()
    fun updateChannel(title: String?, gameId: String?): Boolean =
        if (kick) KickApi.updateChannel(title, gameId) else TwitchApi.updateChannel(title, gameId)
    fun searchCategories(q: String): List<TwitchApi.Category> = if (kick) KickApi.searchCategories(q) else TwitchApi.searchCategories(q)
    fun viewers(): Int? = if (kick) KickApi.viewers() else TwitchApi.viewers()
    fun sendChat(text: String): String? = if (kick) KickApi.sendChat(text) else TwitchApi.sendChat(text)
}
