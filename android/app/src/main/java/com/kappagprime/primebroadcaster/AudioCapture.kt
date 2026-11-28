package com.kappagprime.primebroadcaster

import android.media.AudioRecord
import android.util.Log

// Legge l'audio (del gioco o del microfono) e lo manda così com'è (PCM 16 bit): sulla rete di casa
// pesa pochissimo e non aggiunge il ritardo di una codifica.
class AudioCapture(
    private val record: AudioRecord,
    private val onPcm: (pcm: ByteArray, ptsNs: Long, channels: Int) -> Unit,
) {
    companion object {
        private const val TAG = "PB-Audio"
    }

    val sampleRate = record.sampleRate
    val channels = record.channelCount
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        record.startRecording()
        running = true
        thread = Thread({
            try {
                loop()
            } catch (t: Throwable) {
                Log.w(TAG, "audio fermato: ${t.message}")
            }
        }, "pb-audio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun loop() {
        val bytesPerFrame = 2 * channels
        val chunk = ByteArray(480 * bytesPerFrame) // 10 ms
        var nextNs = 0L // orologio dell'audio: avanza esattamente con i campioni letti
        while (running) {
            val n = record.read(chunk, 0, chunk.size)
            if (n <= 0) {
                if (n < 0) {
                    Log.w(TAG, "lettura audio: $n")
                    Thread.sleep(10)
                }
                continue
            }
            val frames = n / bytesPerFrame
            val durationNs = frames * 1_000_000_000L / sampleRate
            // Il blocco appena letto è iniziato circa "durata" fa; se l'orologio dell'audio si
            // allontana da quello del sistema (pause, salti) si riallinea.
            val estimate = System.nanoTime() - durationNs
            if (nextNs == 0L || kotlin.math.abs(nextNs - estimate) > 40_000_000L) nextNs = estimate
            val pts = nextNs
            nextNs += durationNs
            onPcm(chunk.copyOf(n), pts, channels)
        }
    }

    // Aspetta che il thread sia uscito prima di liberare il registratore (altrimenti l'app si chiude).
    fun stop() {
        running = false
        try {
            record.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(2000)
        } catch (_: Exception) {
        }
        try {
            record.release()
        } catch (_: Exception) {
        }
    }
}
