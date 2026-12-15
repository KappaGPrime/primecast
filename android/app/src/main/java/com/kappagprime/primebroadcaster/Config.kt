package com.kappagprime.primebroadcaster

// Dati pubblici del progetto Supabase (gli stessi del plugin OBS, vedi src/config.hpp).
object Config {
    const val SUPABASE_URL = "https://bvevbmhbezygpfvoldqp.supabase.co"
    const val SUPABASE_KEY = "sb_publishable_xiLPU6FCcOZJRvAVbFcYSg_kuIFgY0X"

    // Indirizzo a cui Supabase rimanda dopo l'accesso con Twitch (va tra i Redirect URLs di Supabase).
    const val LOGIN_REDIRECT = "com.kappagprime.primebroadcaster://login"

    // Regia dal telefono: la "stanza" sul custode (Cloudflare), la stessa a cui si collega il plugin OBS.
    const val FILES_URL = "https://prime-broadcaster-files.killitaly.workers.dev"
    const val CHAT_URL = "https://prime-broadcaster-files.killitaly.workers.dev/v1/chat"
    const val REGIA_URL = "wss://prime-broadcaster-files.killitaly.workers.dev/v1/regia/connect"

    // Assistenza (anche per le richieste sulla privacy e la cancellazione dell'account)
    const val SUPPORT_EMAIL = "primebroadcaster.app@gmail.com"

    // Porte su cui il telefono aspetta OBS (la prima libera).
    const val FIRST_PORT = 9710
    const val LAST_PORT = 9719

    // Diretta dal telefono: ingresso di Twitch (cifrato), quello consigliato da Twitch per tutto il mondo.
    const val TWITCH_INGEST = "rtmps://ingest.global-contribute.live-video.net:443/app/"

}
