package app.mybooks.sources.soulseek

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SoulseekClientTest {

    private fun testClient(readTimeoutMs: Int = 4_000) = SoulseekClient(
        connectTimeoutMs = 4_000,
        searchCollectMs = 700L,
        searchSettleMs = 200L,
        transferReadyTimeoutMs = 5_000L,
        socketReadTimeoutMs = readTimeoutMs,
        allowLoopbackPeers = true,
        pingIntervalMs = 60_000L,
    )

    @Test
    fun loginSuccessAndAuthFailures() = runBlocking {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                // 1. Success
                server.accept().use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val frame = SoulseekProtocol.readFrame(input)
                    val r = LittleEndianReader(frame)
                    assertEquals(SoulseekProtocol.SERVER_LOGIN, r.readInt32())
                    val user = r.readString()
                    val pass = r.readString()
                    assertEquals("alice", user)
                    assertEquals("goodpass", pass)
                    val reply = LittleEndianWriter().apply {
                        writeInt32(SoulseekProtocol.SERVER_LOGIN)
                        writeBool(true)
                        writeString("Hello")
                        writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                        writeString(SoulseekProtocol.md5Hex(pass))
                        writeBool(false)
                    }.toByteArray()
                    writeFramed(sock, reply)
                }
                // 2. INVALIDPASS
                server.accept().use { sock ->
                    SoulseekProtocol.readFrame(BufferedInputStream(sock.getInputStream()))
                    val reply = LittleEndianWriter().apply {
                        writeInt32(SoulseekProtocol.SERVER_LOGIN)
                        writeBool(false)
                        writeString("INVALIDPASS")
                    }.toByteArray()
                    writeFramed(sock, reply)
                }
                // 3. INVALIDUSERNAME with detail
                server.accept().use { sock ->
                    SoulseekProtocol.readFrame(BufferedInputStream(sock.getInputStream()))
                    val reply = LittleEndianWriter().apply {
                        writeInt32(SoulseekProtocol.SERVER_LOGIN)
                        writeBool(false)
                        writeString("INVALIDUSERNAME")
                        writeString("Reserved name")
                    }.toByteArray()
                    writeFramed(sock, reply)
                }
            }

            val client = testClient()
            client.testLogin(SoulseekCredentials("alice", "goodpass", "127.0.0.1", server.localPort))

            try {
                client.testLogin(SoulseekCredentials("alice", "wrongpass", "127.0.0.1", server.localPort))
                fail("Expected SoulseekAuthException for INVALIDPASS")
            } catch (e: SoulseekAuthException) {
                assertEquals("INVALIDPASS", e.reasonCode)
            }

            try {
                client.testLogin(SoulseekCredentials("bad", "pass", "127.0.0.1", server.localPort))
                fail("Expected SoulseekAuthException for INVALIDUSERNAME")
            } catch (e: SoulseekAuthException) {
                assertEquals("INVALIDUSERNAME", e.reasonCode)
                assertTrue(e.message!!.contains("Reserved name"))
            }

            worker.join(3_000)
        }
    }

    @Test
    fun searchCollectsZlibResponseOverIndirectConnectToPeer() = runBlocking {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { mockPeer ->
                val pierceToken = 5050
                val searchTokenCapture = AtomicLong(-1L)

                val peerThread = thread(isDaemon = true) {
                    mockPeer.accept().use { peerSock ->
                        val input = BufferedInputStream(peerSock.getInputStream())
                        val init = SoulseekProtocol.decodePeerInitMessage(SoulseekProtocol.readFrame(input))
                        assertTrue(init is PeerInitMessage.PierceFireWall)
                        assertEquals(pierceToken, (init as PeerInitMessage.PierceFireWall).token)

                        val token = searchTokenCapture.get().toInt()
                        val resp = SoulseekSearchResponse(
                            username = "bookpeer",
                            token = token,
                            files = listOf(
                                SoulseekSearchFile(
                                    remotePath = "@@share\\Audiobooks\\Frank Herbert - Dune\\Dune.m4b",
                                    sizeBytes = 420_000_000L,
                                    bitrateKbps = 64,
                                    durationSeconds = 75_600,
                                ),
                            ),
                            slotAvailable = true,
                            uploadSpeedBytesPerSec = 1_500_000L,
                            queueLength = 0,
                        )
                        peerSock.getOutputStream().write(SoulseekProtocol.encodeFileSearchResponse(resp))
                        peerSock.getOutputStream().flush()
                        Thread.sleep(150)
                    }
                }

                val serverThread = thread(isDaemon = true) {
                    server.accept().use { sock ->
                        val input = BufferedInputStream(sock.getInputStream())
                        handleLoginSuccess(sock, input)
                        while (true) {
                            val frame = runCatching { SoulseekProtocol.readFrame(input) }.getOrNull() ?: break
                            val r = LittleEndianReader(frame)
                            if (r.readInt32() == SoulseekProtocol.SERVER_FILE_SEARCH) {
                                val searchToken = r.readInt32()
                                val query = r.readString()
                                assertEquals("Dune", query)
                                searchTokenCapture.set(searchToken.toLong())
                                val connect = LittleEndianWriter().apply {
                                    writeInt32(SoulseekProtocol.SERVER_CONNECT_TO_PEER)
                                    writeString("bookpeer")
                                    writeString("P")
                                    writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                                    writeInt32(mockPeer.localPort)
                                    writeInt32(pierceToken)
                                    writeBool(false)
                                }.toByteArray()
                                writeFramed(sock, connect)
                                break
                            }
                        }
                        Thread.sleep(300)
                    }
                }

                val client = testClient()
                try {
                    val creds = SoulseekCredentials("alice", "pass", "127.0.0.1", server.localPort)
                    val results = client.search(creds, "Dune")
                    assertEquals(1, results.size)
                    assertEquals("bookpeer", results.single().username)
                    assertEquals(1, results.single().files.size)
                    assertEquals(420_000_000L, results.single().files.single().sizeBytes)
                } finally {
                    client.disconnect()
                    peerThread.join(3_000)
                    serverThread.join(3_000)
                }
            }
        }
    }

    @Test
    fun downloadFileFullHandshakeStreamsExactBytes() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(16_384) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val remotePath = "@@share\\Audiobooks\\Dune\\Chapter 01.mp3"
        val observedOffset = AtomicLong(-1L)
        val statuses = CopyOnWriteArrayList<String>()

        runMockDownloadScenario(
            remotePath = remotePath,
            payload = payload,
            initialPartBytes = null,
            denyReason = null,
            observedOffset = observedOffset,
            statuses = statuses,
        ) { partFile, downloadedSize ->
            assertEquals(payload.size.toLong(), downloadedSize)
            assertEquals(0L, observedOffset.get())
            assertArrayEquals(payload, partFile.readBytes())
            assertTrue(statuses.any { it.contains("Queued with peer (#2)") })
        }
    }

    @Test
    fun queuedDownloadSurvivesControlSocketIdleTimeouts() = runBlocking(Dispatchers.IO) {
        val bytes = ByteArray(1024) { it.toByte() }
        runMockDownloadScenario("Audiobooks/Book/Chapter.mp3", bytes, null, null, AtomicLong(-1L), CopyOnWriteArrayList(),
            queuedMs = 450L, controlReadTimeoutMs = 100) { file, size ->
            assertEquals(bytes.size.toLong(), size)
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test
    fun downloadFileResumesFromExistingPartOffset() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(12_288) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        val resumeAt = 4_096
        val remotePath = "@@share\\Audiobooks\\Dune\\Chapter 02.mp3"
        val observedOffset = AtomicLong(-1L)
        val statuses = CopyOnWriteArrayList<String>()

        runMockDownloadScenario(
            remotePath = remotePath,
            payload = payload,
            initialPartBytes = payload.copyOfRange(0, resumeAt),
            denyReason = null,
            observedOffset = observedOffset,
            statuses = statuses,
        ) { partFile, downloadedSize ->
            assertEquals(payload.size.toLong(), downloadedSize)
            assertEquals(resumeAt.toLong(), observedOffset.get())
            assertArrayEquals(payload, partFile.readBytes())
        }
    }

    @Test
    fun downloadFileThrowsTransferDeniedExceptionOnUploadDenied() = runBlocking(Dispatchers.IO) {
        val remotePath = "@@share\\Audiobooks\\Dune\\Locked.mp3"
        val observedOffset = AtomicLong(-1L)
        val statuses = CopyOnWriteArrayList<String>()

        try {
            runMockDownloadScenario(
                remotePath = remotePath,
                payload = ByteArray(1024),
                initialPartBytes = null,
                denyReason = "Not sharing enough files",
                observedOffset = observedOffset,
                statuses = statuses,
            ) { _, _ ->
                fail("Expected SoulseekTransferDeniedException")
            }
        } catch (e: SoulseekTransferDeniedException) {
            assertEquals("Not sharing enough files", e.reason)
            assertTrue(e.message!!.contains("Not sharing enough files"))
        }
    }

    @Test
    fun defaultPeerAddressPolicyRejectsLoopbackAndInvalidEndpoints() {
        val prodClient = SoulseekClient()
        for (ip in listOf("10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1", "198.18.0.1", "192.0.2.1", "198.51.100.1", "203.0.113.1")) {
            assertFalse(ip, prodClient.isPeerAddressAllowed(ip, 2234))
        }
        assertFalse(prodClient.isPeerAddressAllowed("127.0.0.1", 2234))
        assertFalse(prodClient.isPeerAddressAllowed("0.0.0.0", 2234))
        assertFalse(prodClient.isPeerAddressAllowed("8.8.8.8", 0))
        assertFalse(prodClient.isPeerAddressAllowed("8.8.8.8", 70000))
        assertTrue(prodClient.isPeerAddressAllowed("8.8.8.8", 2234))

        assertFalse(prodClient.isPeerAddressAllowed("008.008.008.008", 2234))
        assertFalse(SoulseekClient(localAddresses = { setOf("8.8.8.8") }).isPeerAddressAllowed("8.8.8.8", 2234))
        val localClient = SoulseekClient(allowLoopbackPeers = true)
        assertTrue(localClient.isPeerAddressAllowed("127.0.0.1", 2234))
        assertFalse(localClient.isPeerAddressAllowed("0.0.0.0", 2234))
    }

    @Test
    fun downloadFileSurvivesIdlePeerSocketCloseAndRepliesOnNewPeerSocket() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(10_240) { i -> ((i * 29 + 11) and 0xFF).toByte() }
        val remotePath = "@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 01.mp3"
        val statuses = CopyOnWriteArrayList<String>()
        val tempDir = Files.createTempDirectory("soulseek-reconnect-p-test").toFile()
        val partFile = File(tempDir, "track-0000.part")
        val transferToken = 909
        val clientWaitPort = AtomicInteger(0)
        val waitPortReady = CountDownLatch(1)
        val newPSocketSawResponse = AtomicReference<PeerMessage.TransferResponse?>(null)

        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { peerP ->
                val serverThread = thread(isDaemon = true) {
                    server.accept().use { sock ->
                        val input = BufferedInputStream(sock.getInputStream())
                        handleLoginSuccess(sock, input)
                        while (true) {
                            val frame = runCatching { SoulseekProtocol.readFrame(input) }.getOrNull() ?: break
                            val r = LittleEndianReader(frame)
                            when (r.readInt32()) {
                                SoulseekProtocol.SERVER_SET_WAIT_PORT -> {
                                    clientWaitPort.set(r.readInt32())
                                    waitPortReady.countDown()
                                }
                                SoulseekProtocol.SERVER_GET_PEER_ADDRESS -> {
                                    val user = r.readString()
                                    val reply = LittleEndianWriter().apply {
                                        writeInt32(SoulseekProtocol.SERVER_GET_PEER_ADDRESS)
                                        writeString(user)
                                        writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                                        writeInt32(peerP.localPort)
                                    }.toByteArray()
                                    writeFramed(sock, reply)
                                }
                            }
                        }
                    }
                }

                val peerThread = thread(isDaemon = true) {
                    // 1. Accept initial "P" connection, acknowledge queue #1, then CLOSE the idle "P" socket.
                    peerP.accept().use { initialPSock ->
                        val pIn = BufferedInputStream(initialPSock.getInputStream())
                        val pOut = initialPSock.getOutputStream()
                        val init = SoulseekProtocol.decodePeerInitMessage(SoulseekProtocol.readFrame(pIn))
                        assertEquals("P", (init as PeerInitMessage.PeerInit).type)
                        val qMsg = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                        assertEquals(remotePath, (qMsg as PeerMessage.QueueUpload).filePath)
                        val piqReq = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                        assertEquals(remotePath, (piqReq as PeerMessage.PlaceInQueueRequest).filePath)

                        pOut.write(SoulseekProtocol.encodePlaceInQueueResponse(remotePath, 1))
                        pOut.flush()
                        Thread.sleep(30)
                    }

                    // Give client's peerReadLoop time to observe the EOF and clean up the old socket.
                    Thread.sleep(100)
                    assertTrue(waitPortReady.await(3, TimeUnit.SECONDS))
                    val port = clientWaitPort.get()
                    assertTrue(port > 0)

                    // 2. Open a brand-new "P" socket back to the client, send TransferRequest, and read TransferResponse on it.
                    Socket("127.0.0.1", port).use { newPSock ->
                        val newIn = BufferedInputStream(newPSock.getInputStream())
                        val newOut = newPSock.getOutputStream()
                        newOut.write(SoulseekProtocol.encodePeerInit("peer1", "P", 0))
                        newOut.write(
                            SoulseekProtocol.encodeTransferRequest(
                                direction = SoulseekProtocol.DIRECTION_UPLOAD,
                                token = transferToken,
                                filePath = remotePath,
                                fileSize = payload.size.toLong(),
                            ),
                        )
                        newOut.flush()

                        val resp = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(newIn))
                        assertTrue(resp is PeerMessage.TransferResponse)
                        val transferResp = resp as PeerMessage.TransferResponse
                        assertEquals(transferToken, transferResp.token)
                        assertTrue(transferResp.allowed)
                        newPSocketSawResponse.set(transferResp)

                        // 3. Open inbound "F" socket to deliver the file stream.
                        Socket("127.0.0.1", port).use { fSock ->
                            val fOut = fSock.getOutputStream()
                            val fIn = fSock.getInputStream()
                            fOut.write(SoulseekProtocol.encodePeerInit("peer1", "F", 0))
                            fOut.write(SoulseekProtocol.encodeFileTransferInit(transferToken))
                            fOut.flush()

                            val offset = SoulseekProtocol.decodeFileOffset(fIn)
                            assertEquals(0L, offset)
                            fOut.write(payload)
                            fOut.flush()
                        }
                        Thread.sleep(100)
                    }
                }

                val client = testClient()
                try {
                    val creds = SoulseekCredentials("alice", "pass", "127.0.0.1", server.localPort)
                    val downloaded = client.downloadFile(
                        credentials = creds,
                        username = "peer1",
                        remotePath = remotePath,
                        expectedSize = payload.size.toLong(),
                        partFile = partFile,
                        onStatus = { statuses += it },
                        onProgress = { _, _ -> },
                    )
                    assertEquals(payload.size.toLong(), downloaded)
                    assertArrayEquals(payload, partFile.readBytes())
                    assertTrue(newPSocketSawResponse.get()?.allowed == true)
                    assertTrue(statuses.any { it.contains("Queued with peer (#1)") })
                } finally {
                    client.disconnect()
                    peerThread.join(3_000)
                    serverThread.join(3_000)
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun downloadFileHandlesCaseInsensitivePeerUsernames() = runBlocking(Dispatchers.IO) {
        val payload = ByteArray(8_192) { i -> ((i * 13 + 5) and 0xFF).toByte() }
        val remotePath = "@@share\\Audiobooks\\Frank Herbert\\Dune\\Dune.m4b"
        val tempDir = Files.createTempDirectory("soulseek-case-user-test").toFile()
        val partFile = File(tempDir, "track-0000.part")
        val transferToken = 1234
        val clientWaitPort = AtomicInteger(0)
        val waitPortReady = CountDownLatch(1)
        val observedGetPeerAddressUser = AtomicReference<String?>(null)

        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { peerP ->
                val serverThread = thread(isDaemon = true) {
                    server.accept().use { sock ->
                        val input = BufferedInputStream(sock.getInputStream())
                        handleLoginSuccess(sock, input)
                        while (true) {
                            val frame = runCatching { SoulseekProtocol.readFrame(input) }.getOrNull() ?: break
                            val r = LittleEndianReader(frame)
                            when (r.readInt32()) {
                                SoulseekProtocol.SERVER_SET_WAIT_PORT -> {
                                    clientWaitPort.set(r.readInt32())
                                    waitPortReady.countDown()
                                }
                                SoulseekProtocol.SERVER_GET_PEER_ADDRESS -> {
                                    val requestedUser = r.readString()
                                    observedGetPeerAddressUser.set(requestedUser)
                                    // Reply with lowercase username while client requested mixed-case "BookPeer".
                                    val reply = LittleEndianWriter().apply {
                                        writeInt32(SoulseekProtocol.SERVER_GET_PEER_ADDRESS)
                                        writeString(requestedUser.lowercase())
                                        writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                                        writeInt32(peerP.localPort)
                                    }.toByteArray()
                                    writeFramed(sock, reply)
                                }
                            }
                        }
                    }
                }

                val peerThread = thread(isDaemon = true) {
                    peerP.accept().use { initialPSock ->
                        val pIn = BufferedInputStream(initialPSock.getInputStream())
                        SoulseekProtocol.readFrame(pIn) // PeerInit
                        val qMsg = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                        assertEquals(remotePath, (qMsg as PeerMessage.QueueUpload).filePath)
                        SoulseekProtocol.readFrame(pIn) // PlaceInQueueRequest
                    }

                    Thread.sleep(80)
                    assertTrue(waitPortReady.await(3, TimeUnit.SECONDS))
                    val port = clientWaitPort.get()

                    // Reconnect inbound with lowercase "bookpeer" on both "P" and "F" sockets.
                    Socket("127.0.0.1", port).use { newPSock ->
                        val newIn = BufferedInputStream(newPSock.getInputStream())
                        val newOut = newPSock.getOutputStream()
                        newOut.write(SoulseekProtocol.encodePeerInit("bookpeer", "P", 0))
                        newOut.write(
                            SoulseekProtocol.encodeTransferRequest(
                                direction = SoulseekProtocol.DIRECTION_UPLOAD,
                                token = transferToken,
                                filePath = remotePath,
                                fileSize = payload.size.toLong(),
                            ),
                        )
                        newOut.flush()

                        val resp = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(newIn))
                        assertTrue(resp is PeerMessage.TransferResponse && resp.allowed && resp.token == transferToken)

                        Socket("127.0.0.1", port).use { fSock ->
                            val fOut = fSock.getOutputStream()
                            val fIn = fSock.getInputStream()
                            fOut.write(SoulseekProtocol.encodePeerInit("bookpeer", "F", 0))
                            fOut.write(SoulseekProtocol.encodeFileTransferInit(transferToken))
                            fOut.flush()

                            val offset = SoulseekProtocol.decodeFileOffset(fIn)
                            assertEquals(0L, offset)
                            fOut.write(payload)
                            fOut.flush()
                        }
                        Thread.sleep(100)
                    }
                }

                val client = testClient()
                try {
                    val creds = SoulseekCredentials("alice", "pass", "127.0.0.1", server.localPort)
                    val downloaded = client.downloadFile(
                        credentials = creds,
                        username = "BookPeer",
                        remotePath = remotePath,
                        expectedSize = payload.size.toLong(),
                        partFile = partFile,
                        onStatus = { },
                        onProgress = { _, _ -> },
                    )
                    assertEquals("BookPeer", observedGetPeerAddressUser.get())
                    assertEquals(payload.size.toLong(), downloaded)
                    assertArrayEquals(payload, partFile.readBytes())
                } finally {
                    client.disconnect()
                    peerThread.join(3_000)
                    serverThread.join(3_000)
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun runMockDownloadScenario(
        remotePath: String,
        payload: ByteArray,
        initialPartBytes: ByteArray?,
        denyReason: String?,
        observedOffset: AtomicLong,
        statuses: CopyOnWriteArrayList<String>,
        queuedMs: Long = 50L,
        controlReadTimeoutMs: Int = 4_000,
        verify: (File, Long) -> Unit,
    ) {
        val tempDir = Files.createTempDirectory("soulseek-client-test").toFile()
        val partFile = File(tempDir, "track-0000.part")
        if (initialPartBytes != null) {
            partFile.writeBytes(initialPartBytes)
        }

        val transferToken = 777
        val fPierceToken = 888
        val serverSockRef = AtomicReference<Socket?>(null)

        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { peerP ->
                ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { peerF ->
                    val peerFThread = if (denyReason == null) {
                        thread(isDaemon = true) {
                            peerF.accept().use { fSock ->
                                val fIn = fSock.getInputStream()
                                val pierce = SoulseekProtocol.decodePeerInitMessage(SoulseekProtocol.readFrame(fIn))
                                assertEquals(fPierceToken, (pierce as PeerInitMessage.PierceFireWall).token)

                                val fOut = fSock.getOutputStream()
                                fOut.write(SoulseekProtocol.encodeFileTransferInit(transferToken))
                                fOut.flush()

                                val offset = SoulseekProtocol.decodeFileOffset(fIn)
                                observedOffset.set(offset)
                                val start = offset.toInt().coerceIn(0, payload.size)
                                fOut.write(payload, start, payload.size - start)
                                fOut.flush()
                            }
                        }
                    } else null

                    val peerPThread = thread(isDaemon = true) {
                        peerP.accept().use { pSock ->
                            val pIn = BufferedInputStream(pSock.getInputStream())
                            val pOut = pSock.getOutputStream()
                            val init = SoulseekProtocol.decodePeerInitMessage(SoulseekProtocol.readFrame(pIn))
                            assertEquals("P", (init as PeerInitMessage.PeerInit).type)

                            val qMsg = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                            assertEquals(remotePath, (qMsg as PeerMessage.QueueUpload).filePath)
                            val piqReq = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                            assertEquals(remotePath, (piqReq as PeerMessage.PlaceInQueueRequest).filePath)

                            if (denyReason != null) {
                                pOut.write(SoulseekProtocol.encodeUploadDenied(remotePath, denyReason))
                                pOut.flush()
                                Thread.sleep(150)
                                return@use
                            }

                            pOut.write(SoulseekProtocol.encodePlaceInQueueResponse(remotePath, 2))
                            pOut.flush()
                            Thread.sleep(queuedMs)
                            pOut.write(
                                SoulseekProtocol.encodeTransferRequest(
                                    direction = SoulseekProtocol.DIRECTION_UPLOAD,
                                    token = transferToken,
                                    filePath = remotePath,
                                    fileSize = payload.size.toLong(),
                                ),
                            )
                            pOut.flush()

                            val resp = SoulseekProtocol.decodePeerMessage(SoulseekProtocol.readFrame(pIn))
                            assertTrue(resp is PeerMessage.TransferResponse)
                            assertEquals(transferToken, (resp as PeerMessage.TransferResponse).token)
                            assertTrue(resp.allowed)

                            // Ask server to instruct client to connect to peerF with PierceFireWall("F")
                            val sSock = requireNotNull(serverSockRef.get())
                            val connectF = LittleEndianWriter().apply {
                                writeInt32(SoulseekProtocol.SERVER_CONNECT_TO_PEER)
                                writeString("peer1")
                                writeString("F")
                                writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                                writeInt32(peerF.localPort)
                                writeInt32(fPierceToken)
                                writeBool(false)
                            }.toByteArray()
                            writeFramed(sSock, connectF)
                            Thread.sleep(300)
                        }
                    }

                    val serverThread = thread(isDaemon = true) {
                        server.accept().use { sock ->
                            serverSockRef.set(sock)
                            val input = BufferedInputStream(sock.getInputStream())
                            handleLoginSuccess(sock, input)
                            while (true) {
                                val frame = runCatching { SoulseekProtocol.readFrame(input) }.getOrNull() ?: break
                                val r = LittleEndianReader(frame)
                                if (r.readInt32() == SoulseekProtocol.SERVER_GET_PEER_ADDRESS) {
                                    val user = r.readString()
                                    val reply = LittleEndianWriter().apply {
                                        writeInt32(SoulseekProtocol.SERVER_GET_PEER_ADDRESS)
                                        writeString(user)
                                        writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
                                        writeInt32(peerP.localPort)
                                    }.toByteArray()
                                    writeFramed(sock, reply)
                                }
                            }
                        }
                    }

                    val client = testClient(controlReadTimeoutMs)
                    val lastProgress = AtomicLong(0L)
                    try {
                        val creds = SoulseekCredentials("alice", "pass", "127.0.0.1", server.localPort)
                        val downloaded = client.downloadFile(
                            credentials = creds,
                            username = "peer1",
                            remotePath = remotePath,
                            expectedSize = payload.size.toLong(),
                            partFile = partFile,
                            onStatus = { statuses += it },
                            onProgress = { done, _ -> lastProgress.set(done) },
                        )
                        assertEquals(payload.size.toLong(), lastProgress.get())
                        verify(partFile, downloaded)
                    } finally {
                        client.disconnect()
                        peerFThread?.join(3_000)
                        peerPThread.join(3_000)
                        serverThread.join(3_000)
                        tempDir.deleteRecursively()
                    }
                }
            }
        }
    }

    private fun handleLoginSuccess(sock: Socket, input: BufferedInputStream) {
        val frame = SoulseekProtocol.readFrame(input)
        val r = LittleEndianReader(frame)
        assertEquals(SoulseekProtocol.SERVER_LOGIN, r.readInt32())
        r.readString()
        val pass = r.readString()
        val reply = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.SERVER_LOGIN)
            writeBool(true)
            writeString("Mock Server")
            writeInt32(SoulseekProtocol.ipStringToInt("127.0.0.1"))
            writeString(SoulseekProtocol.md5Hex(pass))
            writeBool(false)
        }.toByteArray()
        writeFramed(sock, reply)
    }

    private fun writeFramed(sock: Socket, body: ByteArray) {
        val out = sock.getOutputStream()
        synchronized(out) {
            out.write(LittleEndianWriter(4).apply { writeInt32(body.size) }.toByteArray())
            out.write(body)
            out.flush()
        }
    }
}
