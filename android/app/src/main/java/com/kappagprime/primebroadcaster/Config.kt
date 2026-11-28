package com.kappagprime.primebroadcaster

// Dati pubblici del progetto Supabase (gli stessi del plugin OBS, vedi src/config.hpp).
object Config {
    const val SUPABASE_URL = "https://bvevbmhbezygpfvoldqp.supabase.co"
    const val SUPABASE_KEY = "sb_publishable_xiLPU6FCcOZJRvAVbFcYSg_kuIFgY0X"

    // Indirizzo a cui Supabase rimanda dopo l'accesso con Twitch (va tra i Redirect URLs di Supabase).
    const val LOGIN_REDIRECT = "com.kappagprime.primebroadcaster://login"

    // Porte su cui il telefono aspetta OBS (la prima libera).
    const val FIRST_PORT = 9710
    const val LAST_PORT = 9719
}
