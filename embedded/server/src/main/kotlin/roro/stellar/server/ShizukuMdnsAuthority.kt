package roro.stellar.server

import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets

/**
 * shell 侧 mDNS 应答权（2026-11-08，用户要求「让 Shizuku 稳定连到我们」）。
 *
 * <p>为什么必须在 shell 侧：
 * App 进程会被系统塞进 frozen cgroup（灭屏/后台），mDNS 应答跟着停；
 * 而且真 adbd 在同一台机器上应答比 Java 层快，缓存 TTL 又是 120 秒，
 * 抢答永远有输有赢——真机已经实测到「一次连到我们、一次连到真 adbd」。
 *
 * <p>本类跑在 stellar_server（uid 2000）里，做两件事：
 * 1. 收到 `_adb-tls-connect._tcp` 查询时，立刻回答**我们的**实例（指向 5555 假 adbd）；
 * 2. 看到真 adbd 的实例/回答时，按**它自己的** SRV target+port 回放 TTL=0 的 goodbye，
 *    把它从各客户端缓存里抹掉（2026-11-08 修正：以前用我们的 host/port 发 goodbye，
 *    记录不同，缓存里真 adbd 那条根本没被删掉）。
 *
 * <p>2026-11-08 第二版修正：
 * - 单独应答 `youlong-adb.local` 的 A/AAAA 查询（NsdManager 解析完 SRV 后会再查 A，
 *   以前只处理含 `_adb-tls-connect` 的包，A 查询直接被丢 → 解析失败回退真 adbd）；
 * - `localIPv4()` 扫所有非 loopback 网卡（以前只认 `wlan*`，Wi-Fi 关/多网卡就不应答），
 *   并且每次应答现取，不缓存开机时的地址（DHCP 换 IP 后缓存会指向旧地址）。
 *
 * <p>不监听、不解析 adb 数据流——真正的假 adbd 端口还在 App 侧，本类只负责「发现」这一跳。
 */
object ShizukuMdnsAuthority {

    private const val TAG = "ShizukuMdnsAuthority"

    /**
     * 2026-11-08（用户反馈：无线调试"一直搜索不到服务"；喵喵喵~ 复核）：
     * 这个接管**默认关闭**。
     *
     * 它做的事是"把真 adbd 的 mDNS 记录用 TTL=0 goodbye 抹掉，再把
     * `_adb-tls-connect` 应答成我们的明文 5555"。但 5555 没有 TLS / 没有
     * SPAKE2 配对，在无线调试这套协议里不是合法端点——于是系统的真实配对端点
     * 被我们抹掉、客户端的配对流程又连不上我们，表现就是"扫描不到配对服务"。
     *
     * 9.9.195 之后 Shizuku 服务端是我们自己带 LD_PRELOAD 启动的，根本不需要抢
     * adbd 的发现权；假 adbd 的固定端口是给"直连 127.0.0.1:5555"的客户端用的，
     * 它们不靠 mDNS。所以默认关闭，纯实验用途：
     * 创建 `/data/local/tmp/stellar_guard/mdns_override` 才启用。
     */
    @Volatile
    private var overrideEnabled: Boolean = false

    private fun switchOn(): Boolean = try {
        java.io.File("/data/local/tmp/stellar_guard/mdns_override").exists()
    } catch (_: Throwable) {
        false
    }
    private const val MDNS_GROUP = "224.0.0.251"
    private const val MDNS_PORT = 5353
    private const val CONNECT_TYPE = "_adb-tls-connect._tcp.local"

    /** SRV 的 target 主机名；A 记录也用同一个名字。 */
    private const val HOST_FQDN = "youlong-adb.local"

    /** 我们的假 adbd 端口（App 侧固定监听）。 */
    private const val FAKE_ADB_PORT = 5555

    private const val TYPE_A = 1
    private const val TYPE_PTR = 12
    private const val TYPE_AAAA = 28
    private const val TYPE_SRV = 33
    private const val TYPE_ANY = 255

    /** 应答 TTL：120 秒，与真 adbd 一致。 */
    private const val TTL = 120

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var socket: MulticastSocket? = null

    @Volatile
    private var ourInstance: String = ""

    private class SrvRecord(val target: String, val port: Int)

    /** 真 adbd 的 SRV：instance → (target, port)。 */
    private val realSrvs = HashMap<String, SrvRecord>()

    /** 主机名 → IPv4 原始字节（来自网络里收到的 A 记录）。 */
    private val hostAddrs = HashMap<String, ByteArray>()

    @Synchronized
    fun start() {
        if (running) return
        overrideEnabled = switchOn()
        if (!overrideEnabled) {
            Log.i(
                TAG,
                "mDNS 接管默认关闭（无线调试走系统自己的配对）；如需实验请创建 " +
                        "/data/local/tmp/stellar_guard/mdns_override"
            )
            return
        }
        running = true
        ourInstance = buildOurInstance()
        thread = Thread({ loop() }, "youlong-mdns-authority").also {
            it.isDaemon = true
            it.start()
        }
        Log.i(TAG, "started, ourInstance=$ourInstance")
    }

    @Synchronized
    fun stop() {
        running = false
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        try { thread?.interrupt() } catch (_: Throwable) {}
        thread = null
    }

    private fun buildOurInstance(): String {
        val serial = try {
            android.os.SystemProperties.get("ro.serialno", "youlong")
        } catch (_: Throwable) {
            "youlong"
        }
        val safe = if (serial.isNullOrEmpty()) "youlong" else serial
        return "adb-$safe-youlong"
    }

    private fun loop() {
        var sock: MulticastSocket? = null
        val buf = ByteArray(4096)
        var lastGoodbye = 0L
        while (running) {
            try {
                if (sock == null) {
                    sock = MulticastSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(MDNS_PORT))
                        timeToLive = 255
                        joinGroup(InetAddress.getByName(MDNS_GROUP))
                    }
                    socket = sock
                    Log.i(TAG, "multicast socket ready")
                }

                sock.soTimeout = 1000
                val packet = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(packet)
                    handlePacket(packet.data, packet.length)
                } catch (_: java.net.SocketTimeoutException) {
                    // 超时也要继续跑下面的周期 goodbye
                }

                val now = System.currentTimeMillis()
                if (now - lastGoodbye >= 1000L) {
                    lastGoodbye = now
                    sendGoodbyes(sock)
                }
            } catch (t: Throwable) {
                if (!running) break
                Log.w(TAG, "loop 异常: $t")
                try { sock?.close() } catch (_: Throwable) {}
                sock = null
                socket = null
                try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
            }
        }
        try { sock?.close() } catch (_: Throwable) {}
    }

    // ==================== 收包 ====================

    private fun handlePacket(data: ByteArray, len: Int) {
        if (len < 12) return
        val flags = ((data[2].toInt() and 0xff) shl 8) or (data[3].toInt() and 0xff)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) {
            collectResponse(data, len)
            return
        }

        // 查询：按问题名/类型分别应答（A 查询不带 _adb-tls-connect，必须单独处理）
        val questions = parseQuestions(data, len)
        if (questions.isEmpty()) return
        val addr = localIPv4()                                       // 每次现取，防 DHCP 换 IP
        val answers = ArrayList<Record>()
        var sawConnectQuery = false
        for ((name, type) in questions) {
            val n = name.lowercase().trimEnd('.')
            when {
                n == CONNECT_TYPE.trimEnd('.').lowercase() &&
                        (type == TYPE_PTR || type == TYPE_ANY) -> {
                    sawConnectQuery = true
                    answers += ptrRecord(CONNECT_TYPE, fqdn(ourInstance), TTL)
                    if (addr != null) {
                        answers += srvRecord(fqdn(ourInstance), HOST_FQDN, FAKE_ADB_PORT, TTL)
                        answers += aRecord(HOST_FQDN, addr.address, TTL)
                    }
                }
                n == fqdn(ourInstance).trimEnd('.').lowercase() &&
                        (type == TYPE_SRV || type == TYPE_ANY) -> {
                    if (addr != null) {
                        answers += srvRecord(fqdn(ourInstance), HOST_FQDN, FAKE_ADB_PORT, TTL)
                        answers += aRecord(HOST_FQDN, addr.address, TTL)
                    }
                }
                n == HOST_FQDN.trimEnd('.').lowercase() &&
                        (type == TYPE_A || type == TYPE_ANY) -> {
                    if (addr != null) answers += aRecord(HOST_FQDN, addr.address, TTL)
                }
                n == HOST_FQDN.trimEnd('.').lowercase() && type == TYPE_AAAA -> {
                    // 没有可用的全局 IPv6 时明确回空（NOERROR/0 答案），让客户端回落到 A。
                    // 以前完全不回这个包，客户端会一直等到超时。
                    sendMessage(emptyResponse())
                    continue
                }
            }
        }
        if (answers.isEmpty()) return
        sendMessage(buildMessage(answers))
        if (sawConnectQuery) {
            Log.i(TAG, "answered query with $ourInstance -> ${addr?.hostAddress}:$FAKE_ADB_PORT")
            // 顺手把见过的真 adbd 实例踢掉
            sendGoodbyes(socket)
        }
    }

    private fun parseQuestions(data: ByteArray, len: Int): List<Pair<String, Int>> {
        val qd = ((data[4].toInt() and 0xff) shl 8) or (data[5].toInt() and 0xff)
        val out = ArrayList<Pair<String, Int>>(qd)
        var off = 12
        repeat(qd) {
            val (name, next) = parseName(data, off, len)
            off = next
            if (off + 4 > len) return out
            val type = ((data[off].toInt() and 0xff) shl 8) or (data[off + 1].toInt() and 0xff)
            off += 4
            out.add(name to type)
        }
        return out
    }

    /** 从响应里收集真 adbd 的实例、SRV 的 target+port、以及 A 记录地址。 */
    private fun collectResponse(data: ByteArray, len: Int) {
        val qd = ((data[4].toInt() and 0xff) shl 8) or (data[5].toInt() and 0xff)
        val an = ((data[6].toInt() and 0xff) shl 8) or (data[7].toInt() and 0xff)
        val ns = ((data[8].toInt() and 0xff) shl 8) or (data[9].toInt() and 0xff)
        val ar = ((data[10].toInt() and 0xff) shl 8) or (data[11].toInt() and 0xff)
        var off = 12
        repeat(qd) {
            val (_, next) = parseName(data, off, len)
            off = next + 4
        }
        repeat(an + ns + ar) {
            if (off >= len) return
            val (owner, next) = parseName(data, off, len)
            off = next
            if (off + 10 > len) return
            val type = ((data[off].toInt() and 0xff) shl 8) or (data[off + 1].toInt() and 0xff)
            val ttl = ((data[off + 4].toInt() and 0xff) shl 24) or
                    ((data[off + 5].toInt() and 0xff) shl 16) or
                    ((data[off + 6].toInt() and 0xff) shl 8) or
                    (data[off + 7].toInt() and 0xff)
            val rdlen = ((data[off + 8].toInt() and 0xff) shl 8) or (data[off + 9].toInt() and 0xff)
            val rdOff = off + 10
            if (rdOff + rdlen > len) return
            if (ttl > 0) {
                when (type) {
                    TYPE_A -> if (rdlen == 4) {
                        hostAddrs[owner.lowercase().trimEnd('.')] =
                                data.copyOfRange(rdOff, rdOff + 4)
                    }
                    TYPE_SRV -> {
                        if (rdlen >= 7) {
                            val port = ((data[rdOff + 4].toInt() and 0xff) shl 8) or
                                    (data[rdOff + 5].toInt() and 0xff)
                            val (target, _) = parseName(data, rdOff + 6, len)
                            if (isRealAdbName(owner) && port > 0) {
                                realSrvs[owner.trimEnd('.')] = SrvRecord(target, port)
                            }
                        }
                    }
                    TYPE_PTR -> {
                        val (target, _) = parseName(data, rdOff, len)
                        if (isRealAdbName(target)) {
                            // 只见过 PTR、没有 SRV 时也记下来，goodbye 至少能把 PTR 删掉
                            realSrvs.putIfAbsent(target.trimEnd('.'), SrvRecord("", 0))
                        }
                    }
                }
            }
            off = rdOff + rdlen
        }
    }

    private fun isRealAdbName(name: String): Boolean {
        val n = name.trimEnd('.')
        return n.startsWith("adb-") && n != ourInstance && !n.startsWith("$ourInstance.")
    }

    // ==================== 发 goodbye ====================

    /** 对每个真 adbd 实例按它自己的 SRV target+port 回放 TTL=0。 */
    private fun sendGoodbyes(sock: MulticastSocket?) {
        if (sock == null) return
        val snapshot: List<Pair<String, SrvRecord>>
        synchronized(realSrvs) { snapshot = realSrvs.entries.map { it.key to it.value } }
        if (snapshot.isEmpty()) return

        for ((inst, srv) in snapshot) {
            val records = ArrayList<Record>(3)
            val instFqdn = fqdn(inst)
            records += ptrRecord(CONNECT_TYPE, instFqdn, 0)
            if (srv.target.isNotEmpty()) {
                records += srvRecord(instFqdn, srv.target, srv.port, 0)
                val raw = hostAddrs[srv.target.lowercase().trimEnd('.')]
                if (raw != null) records += aRecord(srv.target, raw, 0)
            }
            try {
                val msg = buildMessage(records)
                sock.send(DatagramPacket(msg, msg.size,
                        InetAddress.getByName(MDNS_GROUP), MDNS_PORT))
            } catch (_: Throwable) {
            }
        }
        // 再把我们的记录补一遍，保证缓存里留下的是我们
        val addr = localIPv4() ?: return
        try {
            val records = listOf(
                    ptrRecord(CONNECT_TYPE, fqdn(ourInstance), TTL),
                    srvRecord(fqdn(ourInstance), HOST_FQDN, FAKE_ADB_PORT, TTL),
                    aRecord(HOST_FQDN, addr.address, TTL))
            val msg = buildMessage(records)
            sock.send(DatagramPacket(msg, msg.size,
                    InetAddress.getByName(MDNS_GROUP), MDNS_PORT))
        } catch (_: Throwable) {
        }
    }

    // ==================== 网卡地址 ====================

    /** 设备当前任意非 loopback IPv4（Shizuku 会连这个地址）；每次现取，不缓存。 */
    private fun localIPv4(): InetAddress? {
        var fallback: InetAddress? = null
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in java.util.Collections.list(ifaces)) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                // 优先真实上网接口，跳过 p2p / 虚拟网卡（有别的候选时才略过这些）
                val preferred = name.startsWith("wlan") || name.startsWith("eth") ||
                        name.startsWith("rmnet") || name.startsWith("en")
                for (a in java.util.Collections.list(nif.inetAddresses)) {
                    val b = a.address ?: continue
                    if (b.size != 4 || a.isLoopbackAddress) continue
                    if (preferred) return a
                    if (fallback == null) fallback = a
                }
            }
        } catch (_: Throwable) {
        }
        return fallback
    }

    // ==================== 记录编码 ====================

    private class Record(val name: String, val type: Int, val data: ByteArray, val ttl: Int)

    private fun fqdn(instance: String): String = "$instance.$CONNECT_TYPE"

    private fun ptrRecord(name: String, target: String, ttl: Int): Record {
        val rdata = ByteArrayOutputStream().also { writeName(it, target) }
        return Record(name, TYPE_PTR, rdata.toByteArray(), ttl)
    }

    private fun srvRecord(owner: String, targetHost: String, port: Int, ttl: Int): Record {
        val rdata = ByteArrayOutputStream().also {
            writeShort(it, 0); writeShort(it, 0); writeShort(it, port)
            writeName(it, targetHost)
        }
        return Record(owner, TYPE_SRV, rdata.toByteArray(), ttl)
    }

    private fun aRecord(owner: String, ipv4: ByteArray, ttl: Int): Record =
            Record(owner, TYPE_A, ipv4.copyOf(4), ttl)

    private fun emptyResponse(): ByteArray {
        val out = ByteArrayOutputStream()
        writeShort(out, 0)
        writeShort(out, 0x8400)
        writeShort(out, 0); writeShort(out, 0); writeShort(out, 0); writeShort(out, 0)
        return out.toByteArray()
    }

    private fun buildMessage(records: List<Record>): ByteArray {
        val out = ByteArrayOutputStream()
        writeShort(out, 0)
        writeShort(out, 0x8400)            // QR + AA
        writeShort(out, 0)                 // QDCOUNT
        writeShort(out, records.size)      // ANCOUNT
        writeShort(out, 0)                 // NSCOUNT
        writeShort(out, 0)                 // ARCOUNT
        for (r in records) {
            writeName(out, r.name)
            writeShort(out, r.type)
            // PTR 共享记录用普通 class；A/SRV 是唯一记录，带 cache-flush 位，
            // 便于覆盖缓存里真 adbd 的那条。
            writeShort(out, if (r.type == TYPE_PTR) 0x0001 else 0x8001)
            writeInt(out, r.ttl)
            writeShort(out, r.data.size)
            out.write(r.data)
        }
        return out.toByteArray()
    }

    private fun sendMessage(bytes: ByteArray) {
        try {
            socket?.send(DatagramPacket(bytes, bytes.size,
                    InetAddress.getByName(MDNS_GROUP), MDNS_PORT))
        } catch (t: Throwable) {
            Log.w(TAG, "应答失败: $t")
        }
    }

    // ==================== 名字/整数 ====================

    /** 读域名，返回 (name, 下一个偏移)；支持压缩指针。 */
    private fun parseName(data: ByteArray, start: Int, len: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var off = start
        var next = -1
        var depth = 0
        while (off in 0 until len && depth < 32) {
            val b = data[off].toInt() and 0xff
            if (b == 0) {
                off += 1
                if (next < 0) next = off
                break
            }
            if ((b and 0xC0) == 0xC0) {
                if (off + 1 >= len) break
                val ptr = ((b and 0x3F) shl 8) or (data[off + 1].toInt() and 0xff)
                if (next < 0) next = off + 2
                off = ptr
                depth++
                continue
            }
            if (off + 1 + b > len) break
            sb.append(String(data, off + 1, b, StandardCharsets.ISO_8859_1)).append('.')
            off += 1 + b
        }
        val name = sb.toString().trimEnd('.')
        return name to (if (next >= 0) next else off)
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        for (part in name.split('.')) {
            if (part.isEmpty()) continue
            val bytes = part.toByteArray(StandardCharsets.UTF_8)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun writeShort(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xff)
        out.write(v and 0xff)
    }

    private fun writeInt(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xff)
        out.write((v ushr 16) and 0xff)
        out.write((v ushr 8) and 0xff)
        out.write(v and 0xff)
    }
}
