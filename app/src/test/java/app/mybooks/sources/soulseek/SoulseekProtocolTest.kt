package app.mybooks.sources.soulseek

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class SoulseekProtocolTest {

    @Test
    fun md5HexMatchesKnownVector() {
        assertEquals("e80b5017098950fc58aad83c8c14978e", SoulseekProtocol.md5Hex("abcdef"))
        assertEquals(32, SoulseekProtocol.md5Hex("alicepassword").length)
        assertTrue(SoulseekProtocol.md5Hex("alicepassword").all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun ipv4LittleEndianReversedWireOrder() {
        val loopback = SoulseekProtocol.ipStringToInt("127.0.0.1")
        val bytes = LittleEndianWriter().apply { writeInt32(loopback) }.toByteArray()
        assertArrayEquals(byteArrayOf(1, 0, 0, 127), bytes)
        assertEquals("127.0.0.1", SoulseekProtocol.ipIntToString(loopback))

        val lan = SoulseekProtocol.ipStringToInt("192.168.1.42")
        val lanBytes = LittleEndianWriter().apply { writeInt32(lan) }.toByteArray()
        assertArrayEquals(byteArrayOf(42, 1, 168.toByte(), 192.toByte()), lanBytes)
        assertEquals("192.168.1.42", SoulseekProtocol.ipIntToString(lan))
    }

    @Test
    fun loginEncodeAndDecodeSuccessAndFailures() {
        val encoded = SoulseekProtocol.encodeLogin("listener", "s3cr3t")
        val frame = SoulseekProtocol.readFrame(ByteArrayInputStream(encoded))
        val r = LittleEndianReader(frame)
        assertEquals(SoulseekProtocol.SERVER_LOGIN, r.readInt32())
        assertEquals("listener", r.readString())
        assertEquals("s3cr3t", r.readString())
        assertEquals(177, r.readInt32())
        assertEquals(SoulseekProtocol.md5Hex("listeners3cr3t"), r.readString())
        assertEquals(1, r.readInt32())
        assertEquals(0, r.remaining)

        val successFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_LOGIN)
            writeBool(true)
            writeString("Welcome")
            writeInt32(SoulseekProtocol.ipStringToInt("203.0.113.7"))
            writeString(SoulseekProtocol.md5Hex("s3cr3t"))
            writeBool(true)
        }.toByteArray()
        val success = SoulseekProtocol.decodeServerMessage(successFrame) as ServerMessage.LoginSuccess
        assertEquals("Welcome", success.motd)
        assertEquals("203.0.113.7", success.ownIp)
        assertTrue(success.isSupporter)

        val invalidPassFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_LOGIN)
            writeBool(false)
            writeString("INVALIDPASS")
        }.toByteArray()
        val invalidPass = SoulseekProtocol.decodeServerMessage(invalidPassFrame) as ServerMessage.LoginFailure
        assertEquals("INVALIDPASS", invalidPass.reason)
        assertNull(invalidPass.detail)
        assertTrue(SoulseekProtocol.friendlyLoginError(invalidPass.reason, invalidPass.detail).contains("password", ignoreCase = true))

        val invalidUserFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_LOGIN)
            writeBool(false)
            writeString("INVALIDUSERNAME")
            writeString("Too short")
        }.toByteArray()
        val invalidUser = SoulseekProtocol.decodeServerMessage(invalidUserFrame) as ServerMessage.LoginFailure
        assertEquals("INVALIDUSERNAME", invalidUser.reason)
        assertEquals("Too short", invalidUser.detail)
        assertTrue(SoulseekProtocol.friendlyLoginError(invalidUser.reason, invalidUser.detail).contains("Too short"))
    }

    @Test
    fun serverControlMessagesEncodeAndDecode() {
        val waitPortFrame = SoulseekProtocol.readFrame(ByteArrayInputStream(SoulseekProtocol.encodeSetWaitPort(55123)))
        val wp = LittleEndianReader(waitPortFrame)
        assertEquals(SoulseekProtocol.SERVER_SET_WAIT_PORT, wp.readInt32())
        assertEquals(55123, wp.readInt32())
        assertEquals(0, wp.readInt32())
        assertEquals(0, wp.readInt32())

        val peerAddrFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_GET_PEER_ADDRESS)
            writeString("sharer")
            writeInt32(SoulseekProtocol.ipStringToInt("198.51.100.9"))
            writeInt32(2234)
            writeInt32(1)
            writeUInt16(2235)
        }.toByteArray()
        val peerAddr = SoulseekProtocol.decodeServerMessage(peerAddrFrame) as ServerMessage.PeerAddress
        assertEquals("sharer", peerAddr.username)
        assertEquals("198.51.100.9", peerAddr.ip)
        assertEquals(2234, peerAddr.port)
        assertEquals(1, peerAddr.obfuscationType)
        assertEquals(2235, peerAddr.obfuscatedPort)

        val connectFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_CONNECT_TO_PEER)
            writeString("peerA")
            writeString("P")
            writeInt32(SoulseekProtocol.ipStringToInt("198.51.100.10"))
            writeInt32(4567)
            writeInt32(9001)
            writeBool(true)
            writeInt32(0)
            writeInt32(0)
        }.toByteArray()
        val connect = SoulseekProtocol.decodeServerMessage(connectFrame) as ServerMessage.ConnectToPeer
        assertEquals("peerA", connect.username)
        assertEquals("P", connect.type)
        assertEquals("198.51.100.10", connect.ip)
        assertEquals(4567, connect.port)
        assertEquals(9001, connect.token)
        assertTrue(connect.privileged)

        val cantFrame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_CANT_CONNECT_TO_PEER)
            writeInt32(42)
        }.toByteArray()
        val cant = SoulseekProtocol.decodeServerMessage(cantFrame) as ServerMessage.CantConnectToPeer
        assertEquals(42, cant.token)

        val searchFrame = SoulseekProtocol.readFrame(ByteArrayInputStream(SoulseekProtocol.encodeFileSearch(7, "Dune")))
        val sr = LittleEndianReader(searchFrame)
        assertEquals(SoulseekProtocol.SERVER_FILE_SEARCH, sr.readInt32())
        assertEquals(7, sr.readInt32())
        assertEquals("Dune", sr.readString())
    }

    @Test
    fun peerInitAndPeerMessagesRoundtrip() {
        val pierce = SoulseekProtocol.decodePeerInitMessage(
            SoulseekProtocol.readFrame(ByteArrayInputStream(SoulseekProtocol.encodePierceFireWall(12345))),
        ) as PeerInitMessage.PierceFireWall
        assertEquals(12345, pierce.token)

        val init = SoulseekProtocol.decodePeerInitMessage(
            SoulseekProtocol.readFrame(ByteArrayInputStream(SoulseekProtocol.encodePeerInit("alice", "P", 0))),
        ) as PeerInitMessage.PeerInit
        assertEquals("alice", init.username)
        assertEquals("P", init.type)
        assertEquals(0, init.token)

        val req = SoulseekProtocol.decodePeerMessage(
            SoulseekProtocol.readFrame(
                ByteArrayInputStream(SoulseekProtocol.encodeTransferRequest(1, 88, "@@share\\Dune.m4b", 123_456_789L)),
            ),
        ) as PeerMessage.TransferRequest
        assertEquals(1, req.direction)
        assertEquals(88, req.token)
        assertEquals("@@share\\Dune.m4b", req.filePath)
        assertEquals(123_456_789L, req.fileSize)

        val respDenied = SoulseekProtocol.decodePeerMessage(
            SoulseekProtocol.readFrame(
                ByteArrayInputStream(SoulseekProtocol.encodeTransferResponse(88, allowed = false, reason = "Cancelled")),
            ),
        ) as PeerMessage.TransferResponse
        assertEquals(88, respDenied.token)
        assertFalse(respDenied.allowed)
        assertEquals("Cancelled", respDenied.reason)

        val place = SoulseekProtocol.decodePeerMessage(
            SoulseekProtocol.readFrame(
                ByteArrayInputStream(SoulseekProtocol.encodePlaceInQueueResponse("@@share\\Dune.m4b", 4)),
            ),
        ) as PeerMessage.PlaceInQueueResponse
        assertEquals(4, place.place)

        val denied = SoulseekProtocol.decodePeerMessage(
            SoulseekProtocol.readFrame(
                ByteArrayInputStream(SoulseekProtocol.encodeUploadDenied("@@share\\Dune.m4b", "File not shared")),
            ),
        ) as PeerMessage.UploadDenied
        assertEquals("File not shared", denied.reason)
    }

    @Test
    fun zlibFileSearchResponseDecodesAttributesSkipsZeroCodeAndIgnoresLockedFiles() {
        val raw = LittleEndianWriter().apply {
            writeString("bookpeer")
            writeInt32(55)
            writeInt32(2)
            // File 1: valid audio with full attributes
            writeByte(1)
            writeString("@@share\\Audiobooks\\Frank Herbert - Dune\\Dune.m4b")
            writeInt64(512_000_000L)
            writeString("m4b")
            writeInt32(5)
            writeInt32(SoulseekProtocol.ATTR_BITRATE); writeInt32(64)
            writeInt32(SoulseekProtocol.ATTR_DURATION); writeInt32(75_600)
            writeInt32(SoulseekProtocol.ATTR_VBR); writeInt32(1)
            writeInt32(SoulseekProtocol.ATTR_SAMPLE_RATE); writeInt32(44_100)
            writeInt32(SoulseekProtocol.ATTR_BIT_DEPTH); writeInt32(16)
            // File 2: code == 0 must be skipped
            writeByte(0)
            writeString("@@share\\Audiobooks\\Frank Herbert - Dune\\Skipped.m4b")
            writeInt64(1000L)
            writeString("")
            writeInt32(0)
            writeBool(true)
            writeInt32(1_250_000)
            writeInt32(0)
            // Trailing optional unknown + 1 locked file that should be ignored
            writeInt32(0)
            writeInt32(1)
            writeByte(1)
            writeString("@@locked\\Secret.m4b")
            writeInt64(9999L)
            writeString("")
            writeInt32(0)
        }.toByteArray()

        val compressed = SoulseekProtocol.zlibCompress(raw)
        val frame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.PEER_FILE_SEARCH_RESPONSE)
            writeRaw(compressed)
        }.toByteArray()

        val decoded = (SoulseekProtocol.decodePeerMessage(frame) as PeerMessage.FileSearchResponse).response
        assertEquals("bookpeer", decoded.username)
        assertEquals(55, decoded.token)
        assertTrue(decoded.slotAvailable)
        assertEquals(1_250_000L, decoded.uploadSpeedBytesPerSec)
        assertEquals(0, decoded.queueLength)
        assertEquals(1, decoded.files.size)
        val f = decoded.files.single()
        assertEquals(512_000_000L, f.sizeBytes)
        assertEquals(64, f.bitrateKbps)
        assertEquals(75_600, f.durationSeconds)
        assertEquals(true, f.vbr)
        assertEquals(44_100, f.sampleRateHz)
        assertEquals(16, f.bitDepth)
    }

    @Test
    fun zipBombIsRejectedByDecompressionCap() {
        val hugeZeroes = ByteArray(256 * 1024)
        val compressed = SoulseekProtocol.zlibCompress(hugeZeroes)
        try {
            SoulseekProtocol.zlibDecompress(compressed, maxBytes = 16 * 1024)
            fail("Expected SoulseekException when decompressed payload exceeds cap")
        } catch (e: SoulseekException) {
            assertTrue(e.message!!.contains("cap", ignoreCase = true))
        }
    }

    @Test
    fun rawFileTransferInitAndOffsetRoundtrip() {
        val initBytes = SoulseekProtocol.encodeFileTransferInit(0x01020304)
        assertEquals(4, initBytes.size)
        assertEquals(0x01020304, SoulseekProtocol.decodeFileTransferInit(ByteArrayInputStream(initBytes)))

        val offsetBytes = SoulseekProtocol.encodeFileOffset(5_000_000_123L)
        assertEquals(8, offsetBytes.size)
        assertEquals(5_000_000_123L, SoulseekProtocol.decodeFileOffset(ByteArrayInputStream(offsetBytes)))
    }

    @Test
    fun usernameValidationAndCredentialRedaction() {
        assertNull(SoulseekProtocol.validateUsername("alice"))
        assertNull(SoulseekProtocol.validateUsername("book lover_99"))
        assertNull(SoulseekProtocol.validateUsername("a".repeat(30)))

        assertNotNull(SoulseekProtocol.validateUsername(""))
        assertNotNull(SoulseekProtocol.validateUsername(" alice"))
        assertNotNull(SoulseekProtocol.validateUsername("alice "))
        assertNotNull(SoulseekProtocol.validateUsername("a".repeat(31)))
        assertNotNull(SoulseekProtocol.validateUsername("al\nice"))
        assertNotNull(SoulseekProtocol.validateUsername("ålice"))

        val creds = SoulseekCredentials("alice", "super-secret-password")
        assertFalse(creds.toString().contains("super-secret-password"))
        assertTrue(creds.toString().contains("alice"))
    }
}
