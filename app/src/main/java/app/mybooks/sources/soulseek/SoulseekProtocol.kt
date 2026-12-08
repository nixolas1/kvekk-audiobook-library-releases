package app.mybooks.sources.soulseek

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Bounded little-endian binary writer for Soulseek wire messages. */
class LittleEndianWriter(initialCapacity: Int = 64) {
    private val out = ByteArrayOutputStream(initialCapacity)

    fun writeByte(value: Int) {
        out.write(value and 0xFF)
    }

    fun writeBool(value: Boolean) {
        out.write(if (value) 1 else 0)
    }

    fun writeUInt16(value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    fun writeInt32(value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    fun writeInt64(value: Long) {
        for (shift in 0..56 step 8) {
            out.write(((value ushr shift) and 0xFFL).toInt())
        }
    }

    fun writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt32(bytes.size)
        out.write(bytes)
    }

    fun writeRaw(bytes: ByteArray) {
        out.write(bytes)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Strict bounds-checked little-endian binary reader for Soulseek wire messages. */
class LittleEndianReader(
    private val data: ByteArray,
    offset: Int = 0,
    private val limit: Int = data.size,
) {
    private var pos: Int = offset

    init {
        require(offset >= 0 && limit >= offset && limit <= data.size) { "Invalid reader bounds" }
    }

    val remaining: Int get() = limit - pos

    fun hasRemaining(count: Int): Boolean = count >= 0 && remaining >= count

    private fun requireBytes(count: Int) {
        if (count < 0 || remaining < count) {
            throw SoulseekException("Truncated Soulseek message (needed $count bytes, $remaining remaining)")
        }
    }

    fun readByte(): Int {
        requireBytes(1)
        return data[pos++].toInt() and 0xFF
    }

    fun readBool(): Boolean = readByte() != 0

    fun readUInt16(): Int {
        requireBytes(2)
        val b0 = data[pos++].toInt() and 0xFF
        val b1 = data[pos++].toInt() and 0xFF
        return b0 or (b1 shl 8)
    }

    fun readInt32(): Int {
        requireBytes(4)
        val b0 = data[pos++].toInt() and 0xFF
        val b1 = data[pos++].toInt() and 0xFF
        val b2 = data[pos++].toInt() and 0xFF
        val b3 = data[pos++].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun readUInt32(): Long = readInt32().toLong() and 0xFFFFFFFFL

    fun readInt64(): Long {
        requireBytes(8)
        var value = 0L
        for (shift in 0..56 step 8) {
            value = value or ((data[pos++].toLong() and 0xFFL) shl shift)
        }
        return value
    }

    fun readBytes(length: Int): ByteArray {
        if (length < 0) throw SoulseekException("Negative length in Soulseek message: $length")
        requireBytes(length)
        val slice = data.copyOfRange(pos, pos + length)
        pos += length
        return slice
    }

    fun readRemaining(): ByteArray = readBytes(remaining)

    fun readString(maxBytes: Int = SoulseekProtocol.MAX_STRING_BYTES): String {
        val length = readInt32()
        if (length < 0 || length > maxBytes) {
            throw SoulseekException("Invalid Soulseek string length: $length")
        }
        return readBytes(length).toString(Charsets.UTF_8)
    }
}

sealed interface ServerMessage {
    data class LoginSuccess(
        val motd: String,
        val ownIp: String,
        val md5Password: String,
        val isSupporter: Boolean,
    ) : ServerMessage

    data class LoginFailure(
        val reason: String,
        val detail: String? = null,
    ) : ServerMessage

    data class PeerAddress(
        val username: String,
        val ip: String,
        val port: Int,
        val obfuscationType: Int = 0,
        val obfuscatedPort: Int = 0,
    ) : ServerMessage

    data class ConnectToPeer(
        val username: String,
        val type: String,
        val ip: String,
        val port: Int,
        val token: Int,
        val privileged: Boolean,
        val obfuscationType: Int = 0,
        val obfuscatedPort: Int = 0,
    ) : ServerMessage

    data class CantConnectToPeer(val token: Int) : ServerMessage

    data class Unknown(val code: Int, val payloadSize: Int) : ServerMessage
}

sealed interface PeerInitMessage {
    data class PierceFireWall(val token: Int) : PeerInitMessage
    data class PeerInit(val username: String, val type: String, val token: Int) : PeerInitMessage
    data class Unknown(val code: Int) : PeerInitMessage
}

sealed interface PeerMessage {
    data class FileSearchResponse(val response: SoulseekSearchResponse) : PeerMessage
    data class TransferRequest(
        val direction: Int,
        val token: Int,
        val filePath: String,
        val fileSize: Long? = null,
    ) : PeerMessage

    data class TransferResponse(
        val token: Int,
        val allowed: Boolean,
        val reason: String? = null,
    ) : PeerMessage

    data class QueueUpload(val filePath: String) : PeerMessage
    data class PlaceInQueueResponse(val filePath: String, val place: Int) : PeerMessage
    data class UploadFailed(val filePath: String) : PeerMessage
    data class UploadDenied(val filePath: String, val reason: String) : PeerMessage
    data class PlaceInQueueRequest(val filePath: String) : PeerMessage
    data class Unknown(val code: Int, val payloadSize: Int) : PeerMessage
}

/** No byte arrived; unlike a partial frame this can be retried for a valid queued download. */
internal class SoulseekIdleTimeoutException : SocketTimeoutException("Soulseek peer is idle")

object SoulseekProtocol {
    const val MAJOR_VERSION = 177
    const val MINOR_VERSION = 1

    const val MAX_FRAME_BYTES = 512 * 1024
    const val MAX_DECOMPRESSED_SEARCH_BYTES = 1024 * 1024
    const val MAX_STRING_BYTES = 4096
    const val MAX_FILES_PER_RESPONSE = SoulseekLimits.MAX_FILES
    const val MAX_ATTRS_PER_FILE = 64

    // Server message codes
    const val SERVER_LOGIN = 1
    const val SERVER_SET_WAIT_PORT = 2
    const val SERVER_GET_PEER_ADDRESS = 3
    const val SERVER_CONNECT_TO_PEER = 18
    const val SERVER_FILE_SEARCH = 26
    const val SERVER_SET_STATUS = 28
    const val SERVER_PING = 32
    const val SERVER_SHARED_FOLDERS_FILES = 35
    const val SERVER_HAVE_NO_PARENT = 71
    const val SERVER_ACCEPT_CHILDREN = 100
    const val SERVER_CANT_CONNECT_TO_PEER = 1001

    // Peer init codes (uint8)
    const val PEER_INIT_PIERCE_FIREWALL = 0
    const val PEER_INIT_HANDSHAKE = 1

    // Peer message codes (uint32)
    const val PEER_FILE_SEARCH_RESPONSE = 9
    const val PEER_TRANSFER_REQUEST = 40
    const val PEER_TRANSFER_RESPONSE = 41
    const val PEER_QUEUE_UPLOAD = 43
    const val PEER_PLACE_IN_QUEUE_RESPONSE = 44
    const val PEER_UPLOAD_FAILED = 46
    const val PEER_UPLOAD_DENIED = 50
    const val PEER_PLACE_IN_QUEUE_REQUEST = 51

    // File attribute codes
    const val ATTR_BITRATE = 0
    const val ATTR_DURATION = 1
    const val ATTR_VBR = 2
    const val ATTR_SAMPLE_RATE = 4
    const val ATTR_BIT_DEPTH = 5

    // Transfer directions
    const val DIRECTION_DOWNLOAD = 0
    const val DIRECTION_UPLOAD = 1

    // User presence status
    const val STATUS_ONLINE = 2

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    /** Converts a little-endian uint32 IPv4 where wire bytes [b0,b1,b2,b3] denote "b3.b2.b1.b0". */
    fun ipIntToString(ip: Int): String =
        "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"

    fun ipStringToInt(ip: String): Int {
        val parts = ip.trim().split('.')
        require(parts.size == 4) { "Invalid IPv4 address: $ip" }
        val octets = parts.map { part ->
            val v = part.toIntOrNull() ?: throw IllegalArgumentException("Invalid IPv4 octet: $part")
            require(v in 0..255) { "IPv4 octet out of range: $v" }
            v
        }
        return (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
    }

    /** Returns null if valid, or a user-facing validation message. */
    fun validateUsername(username: String): String? {
        if (username.isEmpty()) return "Enter your Soulseek username."
        if (username != username.trim()) return "Username cannot start or end with spaces."
        if (username.length > 30) return "Username must be 30 characters or fewer."
        for (ch in username) {
            val code = ch.code
            if (code !in 0x20..0x7E) {
                return "Username can only contain printable ASCII characters."
            }
        }
        return null
    }

    fun friendlyLoginError(reason: String, detail: String? = null): String {
        val normalized = reason.trim().uppercase()
        return when (normalized) {
            "INVALIDPASS" -> "Incorrect Soulseek password."
            "EMPTYPASSWORD" -> "Enter your Soulseek password."
            "INVALIDUSERNAME" -> {
                val extra = detail?.trim()?.takeIf { it.isNotEmpty() }
                if (extra != null) "Invalid Soulseek username: $extra" else "Invalid Soulseek username."
            }
            "INVALIDVERSION" -> "Soulseek server rejected this client version."
            "SVRFULL" -> "The Soulseek server is currently full. Try again later."
            "SVRPRIVATE" -> "This Soulseek server is private."
            else -> if (reason.isNotBlank()) "Soulseek sign-in failed: $reason" else "Soulseek sign-in failed."
        }
    }

    // --- Framing helpers ---

    fun readExact(input: InputStream, count: Int, deadlineNanos: Long = Long.MAX_VALUE): ByteArray {
        require(count >= 0) { "Negative read count: $count" }
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            if (System.nanoTime() > deadlineNanos) throw SoulseekException("Soulseek frame read timed out")
            val read = input.read(buffer, offset, count - offset)
            if (System.nanoTime() > deadlineNanos) throw SoulseekException("Soulseek frame read timed out")
            if (read <= 0) throw EOFException("Unexpected end of Soulseek stream ($offset/$count bytes)")
            offset += read
        }
        return buffer
    }

    fun readFrame(input: InputStream, maxBytes: Int = MAX_FRAME_BYTES, maxControlBytes: Int? = null): ByteArray {
        val first = try { input.read() } catch (_: SocketTimeoutException) { throw SoulseekIdleTimeoutException() }
        if (first < 0) throw EOFException("Soulseek stream closed")
        val deadline = System.nanoTime() + 15_000_000_000L
        val header = byteArrayOf(first.toByte()) + readExact(input, 3, deadline)
        val length = LittleEndianReader(header).readInt32()
        if (length <= 0 || length > maxBytes) {
            throw SoulseekException("Invalid Soulseek frame length: $length")
        }
        // Grow only for bytes actually received, never allocate the advertised size upfront.
        val body = ByteArrayOutputStream(minOf(length, 4096))
        val prefix = if (maxControlBytes != null) readExact(input, minOf(length, 4), deadline) else ByteArray(0)
        if (maxControlBytes != null && length > maxControlBytes && LittleEndianReader(prefix).readInt32() != PEER_FILE_SEARCH_RESPONSE) {
            throw SoulseekException("Soulseek control message exceeded its frame cap")
        }
        body.write(prefix)
        val chunk = ByteArray(minOf(length, 4096))
        var remaining = length - prefix.size
        while (remaining > 0) {
            if (System.nanoTime() > deadline) throw SoulseekException("Soulseek frame read timed out")
            val count = input.read(chunk, 0, minOf(chunk.size, remaining))
            if (System.nanoTime() > deadline) throw SoulseekException("Soulseek frame read timed out")
            if (count <= 0) throw EOFException("Truncated Soulseek frame")
            body.write(chunk, 0, count)
            remaining -= count
        }
        return body.toByteArray()
    }

    private fun frameInt32Code(code: Int, buildPayload: LittleEndianWriter.() -> Unit = {}): ByteArray {
        val payload = LittleEndianWriter().apply(buildPayload).toByteArray()
        return LittleEndianWriter(payload.size + 8).apply {
            writeInt32(4 + payload.size)
            writeInt32(code)
            writeRaw(payload)
        }.toByteArray()
    }

    private fun frameUInt8Code(code: Int, buildPayload: LittleEndianWriter.() -> Unit = {}): ByteArray {
        val payload = LittleEndianWriter().apply(buildPayload).toByteArray()
        return LittleEndianWriter(payload.size + 5).apply {
            writeInt32(1 + payload.size)
            writeByte(code)
            writeRaw(payload)
        }.toByteArray()
    }

    // --- Server message encoders ---

    fun encodeLogin(
        username: String,
        password: String,
        majorVersion: Int = MAJOR_VERSION,
        minorVersion: Int = MINOR_VERSION,
    ): ByteArray = frameInt32Code(SERVER_LOGIN) {
        writeString(username)
        writeString(password)
        writeInt32(majorVersion)
        writeString(md5Hex(username + password))
        writeInt32(minorVersion)
    }

    fun encodeSetWaitPort(
        port: Int,
        obfuscationType: Int = 0,
        obfuscatedPort: Int = 0,
    ): ByteArray = frameInt32Code(SERVER_SET_WAIT_PORT) {
        writeInt32(port)
        writeInt32(obfuscationType)
        writeInt32(obfuscatedPort)
    }

    fun encodeGetPeerAddress(username: String): ByteArray = frameInt32Code(SERVER_GET_PEER_ADDRESS) {
        writeString(username)
    }

    fun encodeConnectToPeer(token: Int, username: String, type: String): ByteArray =
        frameInt32Code(SERVER_CONNECT_TO_PEER) {
            writeInt32(token)
            writeString(username)
            writeString(type)
        }

    fun encodeFileSearch(token: Int, query: String): ByteArray = frameInt32Code(SERVER_FILE_SEARCH) {
        writeInt32(token)
        writeString(query)
    }

    fun encodeSetStatus(status: Int = STATUS_ONLINE): ByteArray = frameInt32Code(SERVER_SET_STATUS) {
        writeInt32(status)
    }

    fun encodeServerPing(): ByteArray = frameInt32Code(SERVER_PING)

    fun encodeSharedFoldersFiles(dirs: Int = 0, files: Int = 0): ByteArray =
        frameInt32Code(SERVER_SHARED_FOLDERS_FILES) {
            writeInt32(dirs)
            writeInt32(files)
        }

    fun encodeHaveNoParent(haveNoParent: Boolean = false): ByteArray =
        frameInt32Code(SERVER_HAVE_NO_PARENT) {
            writeBool(haveNoParent)
        }

    fun encodeAcceptChildren(accept: Boolean = false): ByteArray =
        frameInt32Code(SERVER_ACCEPT_CHILDREN) {
            writeBool(accept)
        }

    fun encodeCantConnectToPeer(token: Int, username: String): ByteArray =
        frameInt32Code(SERVER_CANT_CONNECT_TO_PEER) {
            writeInt32(token)
            writeString(username)
        }

    // --- Server message decoder (takes frame body without leading 4-byte length) ---

    fun decodeServerMessage(frame: ByteArray): ServerMessage {
        val r = LittleEndianReader(frame)
        val code = r.readInt32()
        return when (code) {
            SERVER_LOGIN -> {
                val success = r.readBool()
                if (success) {
                    val motd = r.readString()
                    val ownIp = ipIntToString(r.readInt32())
                    val md5Password = if (r.hasRemaining(4)) r.readString() else ""
                    val isSupporter = if (r.hasRemaining(1)) r.readBool() else false
                    ServerMessage.LoginSuccess(motd, ownIp, md5Password, isSupporter)
                } else {
                    val reason = r.readString()
                    val detail = if (reason == "INVALIDUSERNAME" && r.hasRemaining(4)) r.readString() else null
                    ServerMessage.LoginFailure(reason, detail)
                }
            }
            SERVER_GET_PEER_ADDRESS -> {
                val username = r.readString()
                val ip = ipIntToString(r.readInt32())
                val port = r.readInt32()
                val obfType = if (r.hasRemaining(4)) r.readInt32() else 0
                val obfPort = if (r.hasRemaining(2)) r.readUInt16() else 0
                ServerMessage.PeerAddress(username, ip, port, obfType, obfPort)
            }
            SERVER_CONNECT_TO_PEER -> {
                val username = r.readString()
                val type = r.readString()
                val ip = ipIntToString(r.readInt32())
                val port = r.readInt32()
                val token = r.readInt32()
                val privileged = if (r.hasRemaining(1)) r.readBool() else false
                val obfType = if (r.hasRemaining(4)) r.readInt32() else 0
                val obfPort = if (r.hasRemaining(4)) r.readInt32() else 0
                ServerMessage.ConnectToPeer(username, type, ip, port, token, privileged, obfType, obfPort)
            }
            SERVER_CANT_CONNECT_TO_PEER -> {
                val token = r.readInt32()
                ServerMessage.CantConnectToPeer(token)
            }
            else -> ServerMessage.Unknown(code, r.remaining)
        }
    }

    // --- Peer init encoders/decoder ---

    fun encodePierceFireWall(token: Int): ByteArray = frameUInt8Code(PEER_INIT_PIERCE_FIREWALL) {
        writeInt32(token)
    }

    fun encodePeerInit(username: String, type: String, token: Int = 0): ByteArray =
        frameUInt8Code(PEER_INIT_HANDSHAKE) {
            writeString(username)
            writeString(type)
            writeInt32(token)
        }

    fun decodePeerInitMessage(frame: ByteArray): PeerInitMessage {
        val r = LittleEndianReader(frame)
        return when (val code = r.readByte()) {
            PEER_INIT_PIERCE_FIREWALL -> PeerInitMessage.PierceFireWall(r.readInt32())
            PEER_INIT_HANDSHAKE -> {
                val username = r.readString()
                val type = r.readString()
                val token = r.readInt32()
                PeerInitMessage.PeerInit(username, type, token)
            }
            else -> PeerInitMessage.Unknown(code)
        }
    }

    // --- Peer message encoders/decoder ---

    fun encodeTransferRequest(
        direction: Int,
        token: Int,
        filePath: String,
        fileSize: Long? = null,
    ): ByteArray = frameInt32Code(PEER_TRANSFER_REQUEST) {
        writeInt32(direction)
        writeInt32(token)
        writeString(filePath)
        if (direction == DIRECTION_UPLOAD) {
            writeInt64(requireNotNull(fileSize) { "Upload TransferRequest requires fileSize" })
        }
    }

    fun encodeTransferResponse(
        token: Int,
        allowed: Boolean,
        reason: String? = null,
    ): ByteArray = frameInt32Code(PEER_TRANSFER_RESPONSE) {
        writeInt32(token)
        writeBool(allowed)
        if (!allowed) {
            writeString(reason.orEmpty())
        }
    }

    fun encodeQueueUpload(filePath: String): ByteArray = frameInt32Code(PEER_QUEUE_UPLOAD) {
        writeString(filePath)
    }

    fun encodePlaceInQueueRequest(filePath: String): ByteArray = frameInt32Code(PEER_PLACE_IN_QUEUE_REQUEST) {
        writeString(filePath)
    }

    fun encodePlaceInQueueResponse(filePath: String, place: Int): ByteArray =
        frameInt32Code(PEER_PLACE_IN_QUEUE_RESPONSE) {
            writeString(filePath)
            writeInt32(place)
        }

    fun encodeUploadFailed(filePath: String): ByteArray = frameInt32Code(PEER_UPLOAD_FAILED) {
        writeString(filePath)
    }

    fun encodeUploadDenied(filePath: String, reason: String): ByteArray = frameInt32Code(PEER_UPLOAD_DENIED) {
        writeString(filePath)
        writeString(reason)
    }

    fun encodeFileSearchResponse(response: SoulseekSearchResponse): ByteArray {
        val raw = LittleEndianWriter(256).apply {
            writeString(response.username)
            writeInt32(response.token)
            writeInt32(response.files.size)
            for (file in response.files) {
                writeByte(1)
                writeString(file.remotePath)
                writeInt64(file.sizeBytes)
                writeString("")
                val attrs = mutableListOf<Pair<Int, Int>>()
                file.bitrateKbps?.let { attrs += ATTR_BITRATE to it }
                file.durationSeconds?.let { attrs += ATTR_DURATION to it }
                file.vbr?.let { attrs += ATTR_VBR to (if (it) 1 else 0) }
                file.sampleRateHz?.let { attrs += ATTR_SAMPLE_RATE to it }
                file.bitDepth?.let { attrs += ATTR_BIT_DEPTH to it }
                writeInt32(attrs.size)
                for ((k, v) in attrs) {
                    writeInt32(k)
                    writeInt32(v)
                }
            }
            writeBool(response.slotAvailable)
            writeInt32(response.uploadSpeedBytesPerSec.toInt())
            writeInt32(response.queueLength)
        }.toByteArray()
        val compressed = zlibCompress(raw)
        return frameInt32Code(PEER_FILE_SEARCH_RESPONSE) {
            writeRaw(compressed)
        }
    }

    fun decodePeerMessage(frame: ByteArray, acceptSearchToken: (Int) -> Boolean = { true }): PeerMessage {
        val r = LittleEndianReader(frame)
        val code = r.readInt32()
        return when (code) {
            PEER_FILE_SEARCH_RESPONSE -> {
                val compressed = r.readRemaining()
                // The token is compressed on the wire. Inflate at most its 38-byte header
                // before deciding whether the full response belongs to a current search.
                if (!acceptSearchToken(searchToken(compressed))) return PeerMessage.Unknown(code, compressed.size)
                val decompressed = zlibDecompress(compressed, MAX_DECOMPRESSED_SEARCH_BYTES)
                PeerMessage.FileSearchResponse(decodeSearchResponsePayload(decompressed))
            }
            PEER_TRANSFER_REQUEST -> {
                val direction = r.readInt32()
                val token = r.readInt32()
                val filePath = r.readString()
                val fileSize = if (direction == DIRECTION_UPLOAD) r.readInt64() else null
                PeerMessage.TransferRequest(direction, token, filePath, fileSize)
            }
            PEER_TRANSFER_RESPONSE -> {
                val token = r.readInt32()
                val allowed = r.readBool()
                val reason = if (!allowed && r.hasRemaining(4)) r.readString() else null
                PeerMessage.TransferResponse(token, allowed, reason)
            }
            PEER_QUEUE_UPLOAD -> PeerMessage.QueueUpload(r.readString())
            PEER_PLACE_IN_QUEUE_RESPONSE -> {
                val filePath = r.readString()
                val place = r.readInt32()
                PeerMessage.PlaceInQueueResponse(filePath, place)
            }
            PEER_UPLOAD_FAILED -> PeerMessage.UploadFailed(r.readString())
            PEER_UPLOAD_DENIED -> {
                val filePath = r.readString()
                val reason = if (r.hasRemaining(4)) r.readString() else ""
                PeerMessage.UploadDenied(filePath, reason)
            }
            PEER_PLACE_IN_QUEUE_REQUEST -> PeerMessage.PlaceInQueueRequest(r.readString())
            else -> PeerMessage.Unknown(code, r.remaining)
        }
    }

    private fun searchToken(compressed: ByteArray): Int {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val prefix = ByteArray(38)
            var filled = 0
            fun fill(target: Int) {
                while (filled < target) {
                    val count = try { inflater.inflate(prefix, filled, target - filled) }
                        catch (e: DataFormatException) { throw SoulseekException("Invalid compressed Soulseek header", e) }
                    if (count <= 0) throw SoulseekException("Truncated compressed Soulseek header")
                    filled += count
                }
            }
            fill(4)
            val usernameBytes = LittleEndianReader(prefix).readInt32()
            if (usernameBytes !in 1..30) throw SoulseekException("Invalid search peer username length")
            fill(8 + usernameBytes)
            return LittleEndianReader(prefix, 4 + usernameBytes, 8 + usernameBytes).readInt32()
        } finally { inflater.end() }
    }

    internal fun decodeSearchResponsePayload(decompressed: ByteArray): SoulseekSearchResponse {
        val r = LittleEndianReader(decompressed)
        val username = r.readString(30)
        if (validateUsername(username) != null) throw SoulseekException("Invalid peer username")
        val token = r.readInt32()
        val fileCount = r.readInt32()
        if (fileCount < 0 || fileCount > MAX_FILES_PER_RESPONSE) {
            throw SoulseekException("Invalid file count in search response: $fileCount")
        }
        val files = ArrayList<SoulseekSearchFile>(minOf(fileCount, 1024))
        for (i in 0 until fileCount) {
            val fileCode = r.readByte()
            val filePath = r.readString()
            val size = r.readInt64()
            r.readString() // legacy extension field
            val attrCount = r.readInt32()
            if (attrCount < 0 || attrCount > MAX_ATTRS_PER_FILE) {
                throw SoulseekException("Invalid file attribute count: $attrCount")
            }
            var bitrate: Int? = null
            var duration: Int? = null
            var vbr: Boolean? = null
            var sampleRate: Int? = null
            var bitDepth: Int? = null
            for (a in 0 until attrCount) {
                val attrCode = r.readInt32()
                val attrVal = r.readInt32()
                when (attrCode) {
                    ATTR_BITRATE -> if (attrVal > 0) bitrate = attrVal
                    ATTR_DURATION -> if (attrVal > 0) duration = attrVal
                    ATTR_VBR -> vbr = attrVal != 0
                    ATTR_SAMPLE_RATE -> if (attrVal > 0) sampleRate = attrVal
                    ATTR_BIT_DEPTH -> if (attrVal > 0) bitDepth = attrVal
                }
            }
            if (fileCode != 0 && size >= 0L && SoulseekLimits.validPath(filePath)) {
                files += SoulseekSearchFile(
                    remotePath = filePath,
                    sizeBytes = size,
                    bitrateKbps = bitrate,
                    durationSeconds = duration,
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    vbr = vbr,
                )
            }
        }
        val slotAvailable = r.readBool()
        val uploadSpeed = r.readUInt32()
        val queueLength = r.readInt32().coerceAtLeast(0)
        // Optional trailing unknown / locked files fields are intentionally ignored.
        return SoulseekSearchResponse(
            username = username,
            token = token,
            files = files,
            slotAvailable = slotAvailable,
            uploadSpeedBytesPerSec = uploadSpeed,
            queueLength = queueLength,
        )
    }

    // --- File transfer ("F") raw primitives (no frame header) ---

    fun encodeFileTransferInit(token: Int): ByteArray = LittleEndianWriter(4).apply {
        writeInt32(token)
    }.toByteArray()

    fun decodeFileTransferInit(input: InputStream): Int =
        LittleEndianReader(readExact(input, 4)).readInt32()

    fun encodeFileOffset(offset: Long): ByteArray = LittleEndianWriter(8).apply {
        writeInt64(offset)
    }.toByteArray()

    fun decodeFileOffset(input: InputStream): Long =
        LittleEndianReader(readExact(input, 8)).readInt64()

    // --- Bounded zlib helpers ---

    fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater()
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(maxOf(64, input.size / 2))
            val buffer = ByteArray(4096)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) out.write(buffer, 0, count) else break
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    fun zlibDecompress(
        compressed: ByteArray,
        maxBytes: Int = MAX_DECOMPRESSED_SEARCH_BYTES,
    ): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (!inflater.finished()) {
                val count = try {
                    inflater.inflate(buffer)
                } catch (e: DataFormatException) {
                    throw SoulseekException("Invalid compressed Soulseek payload", e)
                }
                if (count > 0) {
                    total += count
                    if (total > maxBytes) {
                        throw SoulseekException("Soulseek search response exceeded decompression cap ($maxBytes bytes)")
                    }
                    out.write(buffer, 0, count)
                } else {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    throw SoulseekException("Compressed Soulseek payload made no progress")
                }
            }
            if (!inflater.finished()) {
                throw SoulseekException("Truncated compressed Soulseek payload")
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
