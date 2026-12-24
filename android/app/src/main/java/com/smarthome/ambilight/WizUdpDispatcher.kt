package com.smarthome.ambilight

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Local Wi-Fi UDP dispatcher for WiZ smart bulbs.
 *
 * Performance optimizations over v1:
 *   - Pre-cached InetAddress objects (avoids DNS lookup per frame)
 *   - Parallel UDP sends for all 3 lights
 *   - Delta threshold + heartbeat to prevent ESP8266 MCU choke
 *   - Single shared DatagramSocket with thread-safe state tracking
 */
object WizUdpDispatcher {
    private const val PORT = 38899
    private val socket = DatagramSocket()
    val lastStatus = MutableStateFlow("Ready")

    private class DeviceState(
        var r: Int = -1,
        var g: Int = -1,
        var b: Int = -1,
        var lastTime: Long = 0L
    )

    private val states = ConcurrentHashMap<String, DeviceState>()

    // Pre-cached InetAddress map — avoids calling InetAddress.getByName() per frame
    private val addressCache = ConcurrentHashMap<String, InetAddress>()

    private fun getCachedAddress(ipAddress: String): InetAddress {
        return addressCache.computeIfAbsent(ipAddress) { InetAddress.getByName(it) }
    }

    /**
     * Send a color update to a single WiZ bulb, with delta-threshold gating
     * and rate limiting to prevent ESP8266 MCU Wi-Fi buffer congestion.
     *
     * @return true if a packet was actually sent, false if skipped by throttle/delta
     */
    suspend fun setLightColor(ipAddress: String, r: Int, g: Int, b: Int): Boolean {
        return withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val state = states.computeIfAbsent(ipAddress) { DeviceState() }

            // Rate limit: max 1 packet per 120ms per device (smooth ~8 FPS max)
            if (now - state.lastTime < 120) {
                return@withContext false
            }

            // Delta threshold: only send if RGB changed significantly (> 10) OR after 1.5s heartbeat
            val diff = abs(r - state.r) + abs(g - state.g) + abs(b - state.b)
            if (state.r != -1 && diff < 10 && (now - state.lastTime < 1500)) {
                return@withContext false
            }

            try {
                val payload = """{"method":"setPilot","params":{"state":true,"r":$r,"g":$g,"b":$b,"dimming":100}}"""
                val bytes = payload.toByteArray()
                val address = getCachedAddress(ipAddress)
                val packet = DatagramPacket(bytes, bytes.size, address, PORT)
                socket.send(packet)

                state.r = r
                state.g = g
                state.b = b
                state.lastTime = now
                true
            } catch (e: Exception) {
                lastStatus.value = "WiZ ($ipAddress) Error: ${e.message}"
                false
            }
        }
    }

    /**
     * Send a warm amber test pulse to a single WiZ bulb.
     */
    suspend fun testLight(ipAddress: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = """{"method":"setPilot","params":{"state":true,"r":255,"g":180,"b":80,"dimming":100}}"""
            val bytes = payload.toByteArray()
            val address = getCachedAddress(ipAddress)
            val packet = DatagramPacket(bytes, bytes.size, address, PORT)
            socket.send(packet)
            lastStatus.value = "WiZ ($ipAddress): Pulse Sent"
            true
        } catch (e: Exception) {
            lastStatus.value = "WiZ ($ipAddress) Error: ${e.message}"
            false
        }
    }
}
