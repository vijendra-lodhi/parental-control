package com.vijendra.client

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.UUID
import kotlin.concurrent.thread

/** One scan per dialog. All DNS-SD state and UI callbacks run on the main thread. */
internal class LanDiscovery(
    private val manager: NsdManager,
    private val found: (String, String, Int) -> Unit
) : NsdManager.DiscoveryListener, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    @Volatile private var closed = false
    @Volatile private var socket: DatagramSocket? = null

    fun start() {
        runCatching { manager.discoverServices("_pocketnas._tcp.", NsdManager.PROTOCOL_DNS_SD, this) }
        thread(name = "PocketNAS-hotspot") { runCatching { discoverBroadcast() } }
    }

    override fun onServiceFound(service: NsdServiceInfo) {
        main.post {
            if (!closed && service.serviceType.contains("_pocketnas._tcp")) {
                pending.addLast(service)
                resolveNext()
            }
        }
    }

    // Older Android versions permit only one outstanding resolveService call.
    private fun resolveNext() {
        if (closed || resolving || pending.isEmpty()) return
        resolving = true
        val service = pending.removeFirst()
        val callback = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                main.post {
                    resolving = false
                    resolveNext()
                }
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                main.post {
                    val ip = info.host as? Inet4Address
                    if (!closed && ip != null && info.port in 1..65535) {
                        found(info.serviceName.removePrefix("PocketNAS - "), ip.hostAddress!!, info.port)
                    }
                    resolving = false
                    resolveNext()
                }
            }
        }
        runCatching { manager.resolveService(service, callback) }
            .onFailure { callback.onResolveFailed(service, -1) }
    }

    // A tethering interface may exist without a Wi-Fi Network or internet access.
    private fun discoverBroadcast() {
        val targets = NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.interfaceAddresses }
            .filter { it.address.isSiteLocalAddress || it.address.isLinkLocalAddress }
            .mapNotNull { it.broadcast }.distinct()
        if (targets.isEmpty() || closed) return
        val nonce = UUID.randomUUID()
        val query = "PocketNAS/1 discover $nonce".toByteArray()
        val prefix = "PocketNAS/1 $nonce "
        DatagramSocket().use { udp ->
            socket = udp
            udp.broadcast = true
            val packet = DatagramPacket(ByteArray(256), 256)
            repeat(3) {
                if (closed) return
                for (target in targets) {
                    runCatching { udp.send(DatagramPacket(query, query.size, target, 38080)) }
                }
                val deadline = SystemClock.elapsedRealtime() + 1200
                while (!closed) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    udp.soTimeout = remaining.toInt()
                    packet.length = packet.data.size
                    try { udp.receive(packet) } catch (_: SocketTimeoutException) { break }
                    val ip = packet.address as? Inet4Address ?: continue
                    if (!ip.isSiteLocalAddress && !ip.isLinkLocalAddress) continue
                    val reply = String(packet.data, 0, packet.length)
                    if (!reply.startsWith(prefix)) continue
                    val fields = reply.removePrefix(prefix)
                    val port = fields.substringBefore(' ').toIntOrNull() ?: continue
                    val name = fields.substringAfter(' ', "").trim()
                    if (port !in 1..65535 || name.isBlank() || name.any { it.isISOControl() }) continue
                    main.post { if (!closed) found(name, ip.hostAddress!!, port) }
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        socket?.close()
        pending.clear()
        runCatching { manager.stopServiceDiscovery(this) }
    }

    override fun onServiceLost(info: NsdServiceInfo) {}
    override fun onDiscoveryStarted(type: String) {}
    override fun onDiscoveryStopped(type: String) {}
    override fun onStartDiscoveryFailed(type: String, code: Int) {}
    override fun onStopDiscoveryFailed(type: String, code: Int) {}
}
