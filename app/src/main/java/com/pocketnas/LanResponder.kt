package com.pocketnas

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import kotlin.concurrent.thread

/** Companion to DNS-SD on networks where the hotspot owner isn't an NSD client. */
internal class LanResponder(private val name: String) : AutoCloseable {
    @Volatile private var closed = false
    @Volatile private var socket: DatagramSocket? = null

    fun start() = thread(name = "PocketNAS-discovery") {
        try {
            DatagramSocket(38080).use { udp ->
                socket = udp
                val bytes = ByteArray(128)
                val request = DatagramPacket(bytes, bytes.size)
                val query = Regex("PocketNAS/1 discover ([a-f0-9-]{36})")
                while (!closed) {
                    request.length = bytes.size
                    udp.receive(request)
                    if (!request.address.isSiteLocalAddress && !request.address.isLinkLocalAddress) continue
                    val nonce = query.matchEntire(String(bytes, 0, request.length))?.groupValues?.get(1) ?: continue
                    val reply = "PocketNAS/1 $nonce ${ServerService.PORT} $name".toByteArray()
                    runCatching { udp.send(DatagramPacket(reply, reply.size, request.socketAddress)) }
                }
            }
        } catch (e: Exception) {
            if (!closed) Log.w("PocketNAS", "LAN discovery unavailable", e)
        }
    }

    override fun close() {
        closed = true
        socket?.close()
    }
}
