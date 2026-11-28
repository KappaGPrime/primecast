#pragma once

// Dati pubblici del progetto Supabase di Prime Broadcaster.
// L'URL e la chiave "anon"/"publishable" sono pubbliche per definizione:
// la sicurezza dei dati è garantita dalle regole RLS nel database (vedi supabase/schema.sql).
#define PRIMECAST_SUPABASE_URL "https://bvevbmhbezygpfvoldqp.supabase.co"
#define PRIMECAST_SUPABASE_KEY "sb_publishable_xiLPU6FCcOZJRvAVbFcYSg_kuIFgY0X"

// Porta locale usata solo durante il login per ricevere la risposta di Twitch/Supabase.
// Va aggiunta in Supabase -> Authentication -> URL Configuration -> Redirect URLs.
#define PRIMECAST_OAUTH_PORT 47823
#define PRIMECAST_OAUTH_REDIRECT "http://127.0.0.1:47823/callback"

// Limite per singolo file nel piano gratuito di Supabase (50 MB).
#define PRIMECAST_MAX_FILE_BYTES (50LL * 1024 * 1024)

#define PRIMECAST_BUCKET "files"
#define PRIMECAST_URI_PREFIX "primebroadcaster://"

// Custode dei file grandi (Cloudflare Worker + R2, vedi cloud/worker.js).
#define PRIMECAST_FILES_URL "https://prime-broadcaster-files.killitaly.workers.dev"

// Programma per comprimere i video troppo grandi: si scarica la prima volta che serve.
#define PRIMECAST_FFMPEG_URL \
	"https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"
