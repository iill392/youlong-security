package roro.stellar.manager.adb

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.android.org.conscrypt.Conscrypt
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

private const val TAG = "AdbPairClient"

private const val kCurrentKeyHeaderVersion = 1.toByte()
private const val kMinSupportedKeyHeaderVersion = 1.toByte()
private const val kMaxSupportedKeyHeaderVersion = 1.toByte()
private const val kMaxPeerInfoSize = 8192
private const val kMaxPayloadSize = kMaxPeerInfoSize * 2

private const val kExportedKeyLabel = "adb-label\u0000"
private const val kExportedKeySize = 64

private const val kPairingPacketHeaderSize = 6

private class PeerInfo(
        val type: Byte,
        data: ByteArray) {

    val data = ByteArray(kMaxPeerInfoSize - 1)

    init {
        data.copyInto(this.data, 0, 0, data.size.coerceAtMost(kMaxPeerInfoSize - 1))
    }

    enum class Type(val value: Byte) {
        ADB_RSA_PUB_KEY(0.toByte()),
        ADB_DEVICE_GUID(0.toByte()),
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(type)
            put(data)
        }

        Log.d(TAG, "写入对等信息 ${toStringShort()}")
    }

    override fun toString(): String = "PeerInfo(${toStringShort()})"

    fun toStringShort(): String = "type=$type, data=${data.contentToString()}"

    companion object {

        fun readFrom(buffer: ByteBuffer): PeerInfo {
            val type = buffer.get()
            val data = ByteArray(kMaxPeerInfoSize - 1)
            buffer.get(data)
            return PeerInfo(type, data)
        }
    }
}

private class PairingPacketHeader(
        val version: Byte,
        val type: Byte,
        val payload: Int) {

    enum class Type(val value: Byte) {
        SPAKE2_MSG(0.toByte()),
        PEER_INFO(1.toByte())
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(version)
            put(type)
            putInt(payload)
        }

        Log.d(TAG, "写入配对包头 ${toStringShort()}")
    }

    override fun toString(): String = "PairingPacketHeader(${toStringShort()})"

    fun toStringShort(): String = "version=${version.toInt()}, type=${type.toInt()}, payload=$payload"

    companion object {

        fun readFrom(buffer: ByteBuffer): PairingPacketHeader? {
            val version = buffer.get()
            val type = buffer.get()
            val payload = buffer.int

            if (version !in kMinSupportedKeyHeaderVersion..kMaxSupportedKeyHeaderVersion) {
                Log.e(TAG, "配对包头版本不匹配 (我们=$kCurrentKeyHeaderVersion 对方=${version})")
                return null
            }
            if (type != Type.SPAKE2_MSG.value && type != Type.PEER_INFO.value) {
                Log.e(TAG, "未知配对包类型=${type}")
                return null
            }
            if (payload !in 1..kMaxPayloadSize) {
                Log.e(TAG, "头部载荷不在安全载荷大小范围内 (大小=${payload})")
                return null
            }

            val header = PairingPacketHeader(version, type, payload)
            Log.d(TAG, "读取配对包头 ${header.toStringShort()}")
            return header
        }
    }
}

private class PairingContext private constructor(private val nativePtr: Long) {

    val msg: ByteArray

    init {
        msg = nativeMsg(nativePtr)
    }

    fun initCipher(theirMsg: ByteArray) = nativeInitCipher(nativePtr, theirMsg)

    fun encrypt(`in`: ByteArray) = nativeEncrypt(nativePtr, `in`)

    fun decrypt(`in`: ByteArray) = nativeDecrypt(nativePtr, `in`)

    fun destroy() = nativeDestroy(nativePtr)

    private external fun nativeMsg(nativePtr: Long): ByteArray

    private external fun nativeInitCipher(nativePtr: Long, theirMsg: ByteArray): Boolean

    private external fun nativeEncrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDecrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDestroy(nativePtr: Long)

    companion object {

        fun create(password: ByteArray): PairingContext? {
            val nativePtr = nativeConstructor(true, password)
            return if (nativePtr != 0L) PairingContext(nativePtr) else null
        }

        fun createServer(password: ByteArray): PairingContext? {
            val nativePtr = nativeConstructor(false, password)
            return if (nativePtr != 0L) PairingContext(nativePtr) else null
        }

        @JvmStatic
        private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    }
}

@RequiresApi(Build.VERSION_CODES.R)
class AdbPairingClient(private val host: String, private val port: Int, private val pairCode: String, private val key: AdbKey) : Closeable {

    private enum class State {
        Ready,
        ExchangingMsgs,
        ExchangingPeerInfo,
        Stopped
    }

    private lateinit var socket: Socket
    private lateinit var inputStream: DataInputStream
    private lateinit var outputStream: DataOutputStream
    private val transportLock = Any()
    @Volatile
    private var closed = false
    @Volatile
    private var sslSocketRef: SSLSocket? = null

    private val peerInfo: PeerInfo = PeerInfo(PeerInfo.Type.ADB_RSA_PUB_KEY.value, key.adbPublicKey)
    private lateinit var pairingContext: PairingContext
    private var contextDestroyed = false
    private var state: State = State.Ready
    @Volatile
    var onVerified: (() -> Unit)? = null

    fun start(): Boolean {
        if (isClosed()) throw SocketException("pairing client closed")
        setupTlsConnection()
        if (isClosed()) throw SocketException("pairing client closed")

        state = State.ExchangingMsgs

        if (!doExchangeMsgs()) {
            state = State.Stopped
            return false
        }

        state = State.ExchangingPeerInfo

        if (!doExchangePeerInfo()) {
            state = State.Stopped
            return false
        }

        state = State.Stopped
        runCatching { onVerified?.invoke() }
        return true
    }

    private fun setupTlsConnection() {
        val raw = Socket()
        synchronized(transportLock) {
            if (closed) {
                raw.close()
                throw SocketException("pairing client closed before connect")
            }
            socket = raw
        }
        raw.tcpNoDelay = true
        raw.soTimeout = 30000
        raw.connect(java.net.InetSocketAddress(host, port), 10000)
        if (isClosed()) throw SocketException("pairing client closed during connect")

        val sslContext = key.sslContext
        val sslSocket = sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        synchronized(transportLock) {
            if (closed) {
                sslSocket.close()
                throw SocketException("pairing client closed before handshake")
            }
            sslSocketRef = sslSocket
        }
        sslSocket.soTimeout = 30000
        sslSocket.startHandshake()
        if (isClosed()) throw SocketException("pairing client closed during handshake")
        Log.d(TAG, "握手成功")

        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val pairCodeBytes = pairCode.toByteArray()
        val keyMaterial = Conscrypt.exportKeyingMaterial(sslSocket, kExportedKeyLabel, null, kExportedKeySize)
        val passwordBytes = ByteArray(pairCode.length + keyMaterial.size)
        pairCodeBytes.copyInto(passwordBytes)
        keyMaterial.copyInto(passwordBytes, pairCodeBytes.size)

        val pairingContext = PairingContext.create(passwordBytes)
        checkNotNull(pairingContext) { "Unable to create PairingContext." }
        this.pairingContext = pairingContext
    }

    private fun createHeader(type: PairingPacketHeader.Type, payloadSize: Int): PairingPacketHeader =
        PairingPacketHeader(kCurrentKeyHeaderVersion, type.value, payloadSize)

    private fun readHeader(): PairingPacketHeader? {
        val bytes = ByteArray(kPairingPacketHeaderSize)
        inputStream.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return PairingPacketHeader.readFrom(buffer)
    }

    private fun writeHeader(header: PairingPacketHeader, payload: ByteArray) {
        val buffer = ByteBuffer.allocate(kPairingPacketHeaderSize).order(ByteOrder.BIG_ENDIAN)
        header.writeTo(buffer)

        outputStream.write(buffer.array())
        outputStream.write(payload)
        Log.d(TAG, "写入载荷，大小=${payload.size}")
    }

    private fun doExchangeMsgs(): Boolean {
        val msg = pairingContext.msg
        val size = msg.size

        val ourHeader = createHeader(PairingPacketHeader.Type.SPAKE2_MSG, size)
        writeHeader(ourHeader, msg)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.SPAKE2_MSG.value) return false

        val theirMessage = ByteArray(theirHeader.payload)
        inputStream.readFully(theirMessage)

        return pairingContext.initCipher(theirMessage)
    }

    private fun doExchangePeerInfo(): Boolean {
        val buf = ByteBuffer.allocate(kMaxPeerInfoSize).order(ByteOrder.BIG_ENDIAN)
        peerInfo.writeTo(buf)

        val outbuf = pairingContext.encrypt(buf.array()) ?: return false

        val ourHeader = createHeader(PairingPacketHeader.Type.PEER_INFO, outbuf.size)
        writeHeader(ourHeader, outbuf)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.PEER_INFO.value) return false

        val theirMessage = ByteArray(theirHeader.payload)
        inputStream.readFully(theirMessage)

        val decrypted = pairingContext.decrypt(theirMessage) ?: throw AdbInvalidPairingCodeException()
        if (decrypted.size != kMaxPeerInfoSize) {
            Log.e(TAG, "获得大小=${decrypted.size} 对等信息大小=$kMaxPeerInfoSize")
            return false
        }
        
        val theirPeerInfo = PeerInfo.readFrom(ByteBuffer.wrap(decrypted))
        Log.d(TAG, theirPeerInfo.toString())
        return true
    }

    private fun isClosed(): Boolean = closed

    /** 仅主线程取消时调用：打断阻塞 I/O，但不销毁工作线程可能仍在使用的 native 上下文。 */
    fun abort() {
        val ssl: SSLSocket?
        val raw: Socket?
        synchronized(transportLock) {
            closed = true
            ssl = sslSocketRef
            raw = if (::socket.isInitialized) socket else null
        }
        runCatching { ssl?.close() }
        runCatching { raw?.close() }
    }

    override fun close() {
        // close() 由拥有 start() 的工作线程在 finally/use 中调用；此处销毁 native 上下文不会与 native 调用并发。
        abort()
        if (::outputStream.isInitialized) runCatching { outputStream.close() }
        if (::inputStream.isInitialized) runCatching { inputStream.close() }
        runCatching { sslSocketRef?.close() }
        if (::socket.isInitialized) runCatching { socket.close() }
        destroyContextOnce()
    }

    private fun destroyContextOnce() {
        val context = synchronized(this) {
            if (contextDestroyed || !::pairingContext.isInitialized) return
            contextDestroyed = true
            pairingContext
        }
        runCatching { context.destroy() }
    }

    companion object {

        init {
            System.loadLibrary("adb")
        }

        @JvmStatic
        external fun available(): Boolean
    }
}


/**
 * PHOENIX ADB fake pairing server。
 *
 * 协议与上面的 AdbPairingClient 完全对称：
 *   client -> SPAKE2 msg -> server
 *   server -> SPAKE2 msg -> client
 *   client -> PEER_INFO -> server
 *   server -> PEER_INFO -> client
 *
 * TLS 通道由调用方用 AdbKey.serverSslContext 建立并握手。
 */
object AdbPairingServer {

    @JvmStatic
    fun serve(socket: javax.net.ssl.SSLSocket, pairCode: String, devicePublicKey: ByteArray): Boolean {
        var pairingContext: PairingContext? = null
        try {
            val inputStream = DataInputStream(socket.inputStream)
            val outputStream = DataOutputStream(socket.outputStream)

            val exported = Conscrypt.exportKeyingMaterial(
                socket, kExportedKeyLabel, null, kExportedKeySize
            )
            val pairCodeBytes = pairCode.toByteArray()
            val passwordBytes = ByteArray(pairCodeBytes.size + exported.size)
            pairCodeBytes.copyInto(passwordBytes)
            exported.copyInto(passwordBytes, pairCodeBytes.size)

            val context = PairingContext.createServer(passwordBytes) ?: return false
            pairingContext = context

            // 1. 收客户端 SPAKE2，再回服务端 SPAKE2。
            val clientHeader = readServerHeader(inputStream) ?: return false
            if (clientHeader.type != PairingPacketHeader.Type.SPAKE2_MSG.value) return false
            val clientMessage = ByteArray(clientHeader.payload)
            inputStream.readFully(clientMessage)

            val ownMessage = context.msg
            writeServerHeader(
                outputStream,
                PairingPacketHeader(
                    kCurrentKeyHeaderVersion,
                    PairingPacketHeader.Type.SPAKE2_MSG.value,
                    ownMessage.size
                ),
                ownMessage
            )

            if (!context.initCipher(clientMessage)) return false

            // 2. 收客户端 encrypted peer info。
            val peerHeader = readServerHeader(inputStream) ?: return false
            if (peerHeader.type != PairingPacketHeader.Type.PEER_INFO.value) return false
            val theirPeer = ByteArray(peerHeader.payload)
            inputStream.readFully(theirPeer)
            if (context.decrypt(theirPeer) == null) return false

            // 3. 回服务端 encrypted peer info（内容对 PHOENIX 只用于日志）。
            val buf = ByteBuffer.allocate(kMaxPeerInfoSize).order(ByteOrder.BIG_ENDIAN)
            PeerInfo(PeerInfo.Type.ADB_RSA_PUB_KEY.value, devicePublicKey).writeTo(buf)
            val encryptedPeer = context.encrypt(buf.array()) ?: return false
            writeServerHeader(
                outputStream,
                PairingPacketHeader(
                    kCurrentKeyHeaderVersion,
                    PairingPacketHeader.Type.PEER_INFO.value,
                    encryptedPeer.size
                ),
                encryptedPeer
            )

            return true
        } catch (_: Throwable) {
            return false
        } finally {
            runCatching { pairingContext?.destroy() }
        }
    }

    private fun readServerHeader(inputStream: DataInputStream): PairingPacketHeader? {
        val bytes = ByteArray(kPairingPacketHeaderSize)
        inputStream.readFully(bytes)
        return PairingPacketHeader.readFrom(
            ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        )
    }

    private fun writeServerHeader(
        outputStream: DataOutputStream,
        header: PairingPacketHeader,
        payload: ByteArray
    ) {
        val buffer = ByteBuffer.allocate(kPairingPacketHeaderSize).order(ByteOrder.BIG_ENDIAN)
        header.writeTo(buffer)
        outputStream.write(buffer.array())
        outputStream.write(payload)
        outputStream.flush()
    }
}
