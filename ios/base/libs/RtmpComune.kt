package com.pedro.common
class StreamingStatsReport(val bitrate: Long)
interface ConnectChecker { fun onConnectionStarted(url: String); fun onConnectionSuccess(); fun onConnectionFailed(reason: String); fun onDisconnect(); fun onAuthError(); fun onAuthSuccess(); fun onNewBitrate(bitrate: Long) {}; fun onStreamingStats(report: StreamingStatsReport) {} }
