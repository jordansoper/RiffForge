package com.riffforge.share

import com.riffforge.platform.logError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/** Where devices look for each other, and the first port tried for transfers. */
const val SharePort = 47823
private val Group: InetAddress = InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 71, 83))

/** Another device with RiffForge open. */
data class Peer(val id: String, val name: String, val system: String, val address: InetAddress, val port: Int)

/** What a device says about itself. */
@Serializable internal data class Beacon(val riffforge: Int = 1, val id: String, val name: String, val system: String, val port: Int, val leaving: Boolean = false)

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private fun links(): List<NetworkInterface> = runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isPointToPoint && it.ipv4().isNotEmpty() } }.getOrDefault(emptyList())
private fun NetworkInterface.ipv4() = interfaceAddresses.filter { it.address is Inet4Address }

/** This device's addresses on the networks it is on. */
fun ownAddresses(): List<String> = links().filter { !it.isLoopback }.flatMap { l -> l.ipv4().mapNotNull { it.address.hostAddress } }

/** Says that this device is there, every two seconds, and listens for others that do. */
internal class Finder(private val me: Beacon) : AutoCloseable {
    val peers = MutableStateFlow(emptyList<Peer>())
    private val seen = LinkedHashMap<String, Pair<Peer, Long>>()
    @Volatile private var open = true
    private val socket = MulticastSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(SharePort)); soTimeout = 500; broadcast = true; timeToLive = 1 }

    private val listening = thread(name = "share-find", isDaemon = true) {
        val packet = DatagramPacket(ByteArray(2048), 2048)
        val joined = HashSet<String>(); var said = 0L
        try {
            while (open) {
                val now = System.nanoTime() / 1_000_000
                if (said == 0L || now - said >= 2000) {
                    said = now
                    // A network may be joined, or left, at any time.
                    val links = links(); joined.retainAll(links.map { it.key }.toSet())
                    links.forEach { l -> if (joined.add(l.key)) runCatching { socket.joinGroup(InetSocketAddress(Group, 0), l) } }
                    say(me)
                }
                packet.length = 2048
                try { socket.receive(packet); heard(packet, now) } catch (_: SocketTimeoutException) {}
                if (seen.values.removeAll { now - it.second > 7000 }) tell()
            }
        } catch (e: Exception) { if (open) logError("Looking for devices stopped", e) }
    }
    private val NetworkInterface.key get() = name + ipv4().map { it.address }

    /** By multicast and by broadcast, since many a router passes on only one of them. */
    private fun say(b: Beacon) {
        val bytes = json.encodeToString(Beacon.serializer(), b).encodeToByteArray()
        links().forEach { l ->
            runCatching { socket.networkInterface = l; socket.send(DatagramPacket(bytes, bytes.size, Group, SharePort)) }
            l.ipv4().mapNotNull { it.broadcast }.forEach { to -> runCatching { socket.send(DatagramPacket(bytes, bytes.size, to, SharePort)) } }
        }
    }

    private fun heard(p: DatagramPacket, now: Long) {
        val b = runCatching { json.decodeFromString(Beacon.serializer(), String(p.data, 0, p.length)) }.getOrNull() ?: return
        if (b.id == me.id || b.port !in 1..65535 || b.id.length > 64) return
        if (b.leaving) { if (seen.remove(b.id) != null) tell(); return }
        if (seen.size >= 50 && b.id !in seen) return
        // One device may be heard on two networks: the first is kept for as long as it answers.
        val old = seen[b.id]?.first
        val new = Peer(b.id, plain(b.name), plain(b.system), if (old != null && old.port == b.port) old.address else p.address, b.port)
        if (old != null && old.port == b.port && old.address != p.address) return
        seen[b.id] = new to now
        if (old != new) tell()
    }
    private fun tell() { peers.value = seen.values.map { it.first }.sortedBy { it.name.lowercase() } }

    override fun close() {
        if (!open) return
        open = false
        thread(isDaemon = true, name = "share-leave") { runCatching { say(me.copy(leaving = true)) }; socket.close() }
        peers.value = emptyList()
    }
}

/** A name from another device, fit to be shown. */
internal fun plain(name: String) = name.filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Unnamed device" }
