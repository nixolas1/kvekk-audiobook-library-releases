package app.mybooks.sources.soulseek

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Clean-room Soulseek TCP client supporting server login, distributed peer search collection,
 * direct & indirect ("PierceFireWall") peer handshakes, and resumable raw-stream file transfers.
 */
class SoulseekClient(
    private val connectTimeoutMs: Int = 12_000,
    private val searchCollectMs: Long = 4_500L,
    private val searchSettleMs: Long = 2_000L,
    private val transferReadyTimeoutMs: Long = 90_000L,
    private val socketReadTimeoutMs: Int = 30_000,
    private val allowLoopbackPeers: Boolean = false,
    private val pingIntervalMs: Long = 60_000L,
    private val localAddresses: () -> Set<String> = {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { it.inetAddresses.toList() }
            .map { it.hostAddress.orEmpty() }.toSet()
    },
) {
    private val _connectionState = MutableStateFlow<SoulseekConnectionState>(SoulseekConnectionState.Disconnected)
    val connectionState: StateFlow<SoulseekConnectionState> = _connectionState.asStateFlow()

    private val connectMutex = Mutex()
    private val tokenCounter = AtomicInteger(1)
    @Volatile
    private var activeSession: Session? = null

    private fun nextToken(): Int {
        while (true) {
            val current = tokenCounter.get()
            val next = if (current >= 0x7FFF_FFF0) 1 else current + 1
            if (tokenCounter.compareAndSet(current, next)) return current
        }
    }

    suspend fun testLogin(credentials: SoulseekCredentials) = withContext(Dispatchers.IO) {
        val usernameError = SoulseekProtocol.validateUsername(credentials.username)
        if (usernameError != null) throw SoulseekAuthException(usernameError)
        if (credentials.password.isEmpty()) throw SoulseekAuthException("Enter your Soulseek password.")
        if (credentials.serverHost.isBlank() || credentials.serverPort !in 1..65535) {
            throw SoulseekException("Invalid Soulseek server address.")
        }

        val socket = Socket()
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) runCatching { socket.close() }
        }
        try {
            socket.connect(InetSocketAddress(credentials.serverHost, credentials.serverPort), connectTimeoutMs)
            socket.soTimeout = connectTimeoutMs
            val out = socket.getOutputStream()
            val input = BufferedInputStream(socket.getInputStream())
            out.write(SoulseekProtocol.encodeLogin(credentials.username, credentials.password))
            out.flush()

            for (attempt in 0 until 16) {
                currentCoroutineContext().ensureActive()
                val frame = SoulseekProtocol.readFrame(input)
                when (val msg = SoulseekProtocol.decodeServerMessage(frame)) {
                    is ServerMessage.LoginSuccess -> return@withContext
                    is ServerMessage.LoginFailure -> throw SoulseekAuthException(
                        SoulseekProtocol.friendlyLoginError(msg.reason, msg.detail),
                        msg.reason,
                    )
                    else -> Unit
                }
            }
            throw SoulseekException("Soulseek server did not send a login response.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SoulseekException) {
            throw e
        } catch (e: Exception) {
            throw SoulseekException("Could not reach Soulseek server: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            cancelHandle?.dispose()
            runCatching { socket.close() }
        }
    }

    suspend fun ensureConnected(credentials: SoulseekCredentials) {
        ensureSession(credentials)
    }

    private suspend fun ensureSession(credentials: SoulseekCredentials): Session = connectMutex.withLock {
        val existing = activeSession
        if (existing != null && existing.isAlive() && existing.credentials == credentials) {
            return@withLock existing
        }
        closeSession(existing)
        activeSession = null
        _connectionState.value = SoulseekConnectionState.Connecting

        withContext(Dispatchers.IO) {
            val usernameError = SoulseekProtocol.validateUsername(credentials.username)
            if (usernameError != null) {
                _connectionState.value = SoulseekConnectionState.Error(usernameError)
                throw SoulseekAuthException(usernameError)
            }
            if (credentials.password.isEmpty()) {
                _connectionState.value = SoulseekConnectionState.Error("Enter your Soulseek password.")
                throw SoulseekAuthException("Enter your Soulseek password.")
            }

            val serverSocket = Socket()
            val listenSocket = ServerSocket(0)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    runCatching { serverSocket.close() }
                    runCatching { listenSocket.close() }
                }
            }
            try {
                serverSocket.connect(InetSocketAddress(credentials.serverHost, credentials.serverPort), connectTimeoutMs)
                serverSocket.soTimeout = connectTimeoutMs
                val input = BufferedInputStream(serverSocket.getInputStream())
                val out = serverSocket.getOutputStream()

                out.write(SoulseekProtocol.encodeLogin(credentials.username, credentials.password))
                out.flush()

                var loggedIn = false
                for (attempt in 0 until 16) {
                    currentCoroutineContext().ensureActive()
                    val frame = SoulseekProtocol.readFrame(input)
                    when (val msg = SoulseekProtocol.decodeServerMessage(frame)) {
                        is ServerMessage.LoginSuccess -> {
                            loggedIn = true
                            break
                        }
                        is ServerMessage.LoginFailure -> {
                            val friendly = SoulseekProtocol.friendlyLoginError(msg.reason, msg.detail)
                            _connectionState.value = SoulseekConnectionState.Error(friendly)
                            throw SoulseekAuthException(friendly, msg.reason)
                        }
                        else -> Unit
                    }
                }
                if (!loggedIn) {
                    val err = "Soulseek server did not confirm login."
                    _connectionState.value = SoulseekConnectionState.Error(err)
                    throw SoulseekException(err)
                }

                // Switch server socket to blocking read mode once authenticated.
                serverSocket.soTimeout = 0
                val session = Session(
                    credentials = credentials,
                    serverSocket = serverSocket,
                    serverInput = input,
                    serverOut = out,
                    listenSocket = listenSocket,
                )

                // Post-login presence & listener handshake.
                session.sendServer(SoulseekProtocol.encodeSetWaitPort(listenSocket.localPort))
                session.sendServer(SoulseekProtocol.encodeSetStatus(SoulseekProtocol.STATUS_ONLINE))
                session.sendServer(SoulseekProtocol.encodeSharedFoldersFiles(0, 0))
                session.sendServer(SoulseekProtocol.encodeHaveNoParent(false))
                session.sendServer(SoulseekProtocol.encodeAcceptChildren(false))

                activeSession = session
                _connectionState.value = SoulseekConnectionState.Connected(credentials.username, credentials.serverHost)
                startSessionLoops(session)
                session
            } catch (e: CancellationException) {
                runCatching { serverSocket.close() }
                runCatching { listenSocket.close() }
                _connectionState.value = SoulseekConnectionState.Disconnected
                throw e
            } catch (e: SoulseekException) {
                runCatching { serverSocket.close() }
                runCatching { listenSocket.close() }
                _connectionState.value = SoulseekConnectionState.Error(e.message ?: "Soulseek connection failed")
                throw e
            } catch (e: Exception) {
                runCatching { serverSocket.close() }
                runCatching { listenSocket.close() }
                val message = "Could not connect to Soulseek server: ${e.message ?: e.javaClass.simpleName}"
                _connectionState.value = SoulseekConnectionState.Error(message)
                throw SoulseekException(message, e)
            } finally {
                cancelHandle?.dispose()
            }
        }
    }

    suspend fun search(
        credentials: SoulseekCredentials,
        query: String,
    ): List<SoulseekSearchResponse> = withContext(Dispatchers.IO) {
        val cleanQuery = query.take(512).trim()
        if (cleanQuery.isEmpty()) return@withContext emptyList()
        val session = ensureSession(credentials)
        val token = nextToken()
        val active = ActiveSearch()
        synchronized(session.searches) {
            if (session.searches.size >= 4) throw SoulseekException("Too many Soulseek searches. Try again shortly.")
            session.searches[token] = active
        }
        try {
            session.sendServer(SoulseekProtocol.encodeFileSearch(token, cleanQuery))
            val startMs = System.currentTimeMillis()
            val hardDeadline = startMs + searchCollectMs
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!session.isAlive()) break
                val now = System.currentTimeMillis()
                val firstAudio = active.firstAudioAtMs.get()
                val effectiveDeadline = if (firstAudio > 0L && active.responses.size() >= 12) {
                    minOf(hardDeadline, firstAudio + searchSettleMs)
                } else {
                    hardDeadline
                }
                val remaining = effectiveDeadline - now
                if (remaining <= 0L) break
                val received = withTimeoutOrNull(remaining) {
                    active.signal.receiveCatching()
                }
                if (received != null && received.isClosed) break
            }
            active.responses.snapshot()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SoulseekException) {
            throw e
        } catch (e: Exception) {
            throw SoulseekException("Soulseek search failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            session.searches.remove(token, active)
            active.signal.close()
            session.closeInactivePeers()
        }
    }

    suspend fun downloadFile(
        credentials: SoulseekCredentials,
        username: String,
        remotePath: String,
        expectedSize: Long,
        partFile: File,
        onStatus: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        if (SoulseekProtocol.validateUsername(username) != null || !SoulseekLimits.validPath(remotePath)) {
            throw SoulseekException("Invalid Soulseek file reference")
        }
        val session = ensureSession(credentials)
        val userKey = normalizeUsernameKey(username)
        onStatus("Connecting to $username")

        val waiter = DownloadWaiter(remotePath = remotePath, onStatus = onStatus)
        val waiters = session.downloadWaiters.computeIfAbsent(userKey) { CopyOnWriteArrayList() }
        waiters.add(waiter)

        var transferToken: Int? = null
        var pendingTransfer: PendingFileTransfer? = null
        var socketConsumed = false
        try {
            var peerConn = getOrConnectPeer(session, username)
            try {
                peerConn.send(SoulseekProtocol.encodeQueueUpload(remotePath))
                peerConn.send(SoulseekProtocol.encodePlaceInQueueRequest(remotePath))
            } catch (writeErr: IOException) {
                // Reconnect once if a cached peer socket had gone stale.
                session.peerConnections.remove(userKey, peerConn)
                peerConn.close()
                peerConn = getOrConnectPeer(session, username)
                peerConn.send(SoulseekProtocol.encodeQueueUpload(remotePath))
                peerConn.send(SoulseekProtocol.encodePlaceInQueueRequest(remotePath))
            }

            val received = withTimeoutOrNull(transferReadyTimeoutMs) {
                waiter.transferReady.await()
            } ?: throw SoulseekException("Timed out waiting for $username to start file transfer.")
            val transferRequest = received.request

            val fileSize = transferRequest.fileSize ?: expectedSize
            if (fileSize < 0L) throw SoulseekException("Peer reported invalid file size: $fileSize")
            transferToken = transferRequest.token

            partFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val resumeOffset = computeResumeOffset(partFile, fileSize)

            val pending = PendingFileTransfer()
            pendingTransfer = pending
            session.pendingFileTransfers[PendingTransferKey(userKey, transferRequest.token)] = pending

            val responseBytes = SoulseekProtocol.encodeTransferResponse(transferRequest.token, allowed = true)
            val responseConn = received.connection.takeIf { it.isOpen() } ?: getOrConnectPeer(session, username)
            try {
                responseConn.send(responseBytes)
            } catch (_: IOException) {
                session.peerConnections.remove(userKey, responseConn)
                responseConn.close()
                getOrConnectPeer(session, username).send(responseBytes)
            }

            val fileSocket = withTimeoutOrNull(transferReadyTimeoutMs) {
                pending.deferred.await()
            } ?: throw SoulseekException("Timed out waiting for file stream from $username.")
            socketConsumed = true

            streamFileFromPeer(
                session = session,
                socket = fileSocket,
                partFile = partFile,
                resumeOffset = resumeOffset,
                fileSize = fileSize,
                onProgress = onProgress,
            )
            fileSize
        } catch (e: CancellationException) {
            throw e
        } catch (e: SoulseekException) {
            throw e
        } catch (e: Exception) {
            throw SoulseekException("Soulseek transfer failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            waiters.remove(waiter)
            if (waiters.isEmpty()) session.downloadWaiters.remove(userKey, waiters)
            transferToken?.let { token ->
                val key = PendingTransferKey(userKey, token)
                session.pendingFileTransfers.remove(key)
            }
            if (!socketConsumed) {
                pendingTransfer?.closeIfDelivered()
            }
            session.closeInactivePeers()
        }
    }

    fun disconnect() {
        val current = activeSession
        activeSession = null
        closeSession(current)
        _connectionState.value = SoulseekConnectionState.Disconnected
    }

    private fun closeSession(session: Session?) {
        if (session == null) return
        session.close()
    }

    private fun startSessionLoops(session: Session) {
        session.scope.launch { serverReadLoop(session) }
        session.scope.launch { listenAcceptLoop(session) }
        session.scope.launch { pingLoop(session) }
    }

    private suspend fun pingLoop(session: Session) {
        while (session.isAlive()) {
            delay(pingIntervalMs)
            if (!session.isAlive()) break
            try {
                session.sendServer(SoulseekProtocol.encodeServerPing())
            } catch (_: Exception) {
                break
            }
        }
    }

    private suspend fun serverReadLoop(session: Session) {
        try {
            while (session.isAlive()) {
                val frame = SoulseekProtocol.readFrame(session.serverInput, 64 * 1024)
                when (val msg = SoulseekProtocol.decodeServerMessage(frame)) {
                    is ServerMessage.PeerAddress -> {
                        session.peerAddressWaiters.remove(normalizeUsernameKey(msg.username))?.complete(msg)
                    }
                    is ServerMessage.ConnectToPeer -> {
                        if (session.peerAdmission.admit(session.hasActivity(msg.username, msg.type)) &&
                            session.connectionTasks.tryAcquire()) session.scope.launch {
                            try { handleServerConnectToPeer(session, msg) } finally { session.connectionTasks.release() }
                        }
                    }
                    is ServerMessage.CantConnectToPeer -> {
                        session.peerConnectWaiters.remove(msg.token)
                            ?.completeExceptionally(SoulseekException("Peer could not establish connection."))
                    }
                    else -> Unit
                }
            }
        } catch (_: Exception) {
            // Connection closed or failed; fall through to cleanup.
        } finally {
            if (activeSession === session) {
                activeSession = null
                _connectionState.value = SoulseekConnectionState.Disconnected
            }
            session.close()
        }
    }

    private suspend fun listenAcceptLoop(session: Session) {
        try {
            while (session.isAlive()) {
                val socket = session.listenSocket.accept()
                if (!session.trackSocket(socket, download = session.downloadWaiters.isNotEmpty())) continue
                session.scope.launch { handleInboundPeerSocket(session, socket) }
            }
        } catch (_: Exception) {
            // Listener closed during shutdown.
        }
    }

    private suspend fun handleInboundPeerSocket(session: Session, socket: Socket) {
        var handedOff = false
        try {
            socket.soTimeout = connectTimeoutMs
            val input = BufferedInputStream(socket.getInputStream())
            val initFrame = SoulseekProtocol.readFrame(input, 4096)
            when (val init = SoulseekProtocol.decodePeerInitMessage(initFrame)) {
                is PeerInitMessage.PeerInit -> {
                    if (SoulseekProtocol.validateUsername(init.username) != null || !session.hasActivity(init.username, init.type)) return
                    when (init.type) {
                        "P" -> {
                            socket.soTimeout = socketReadTimeoutMs
                            val conn = PeerConnection(init.username, socket, input, socket.getOutputStream())
                            if (init.username.isNotEmpty()) {
                                session.registerPeer(conn)
                            }
                            handedOff = true
                            peerReadLoop(session, conn)
                        }
                        "F" -> {
                            socket.soTimeout = socketReadTimeoutMs
                            val transferToken = SoulseekProtocol.decodeFileTransferInit(input)
                            handedOff = deliverFileSocket(session, init.username, transferToken, socket, input)
                        }
                        else -> Unit
                    }
                }
                is PeerInitMessage.PierceFireWall -> {
                    val waiter = session.peerConnectWaiters.remove(init.token)
                    if (waiter != null) {
                        socket.soTimeout = socketReadTimeoutMs
                        val username = session.peerConnectUsernames.remove(init.token).orEmpty()
                        val conn = PeerConnection(username, socket, input, socket.getOutputStream())
                        if (username.isNotEmpty()) {
                            session.registerPeer(conn)
                        }
                        handedOff = true
                        waiter.complete(conn)
                        peerReadLoop(session, conn)
                    }
                }
                is PeerInitMessage.Unknown -> Unit
            }
        } catch (_: Throwable) {
            // Ignore broken peer sockets.
        } finally {
            if (!handedOff) {
                session.untrackAndClose(socket)
            }
        }
    }

    private suspend fun handleServerConnectToPeer(
        session: Session,
        msg: ServerMessage.ConnectToPeer,
    ) {
        if (!session.hasActivity(msg.username, msg.type) || SoulseekProtocol.validateUsername(msg.username) != null ||
            !isPeerAddressAllowed(msg.ip, msg.port)) return
        val socket = Socket()
        if (!session.trackSocket(socket, msg.ip, session.hasPendingDownload(msg.username))) return
        var handedOff = false
        try {
            socket.connect(InetSocketAddress(msg.ip, msg.port), connectTimeoutMs)
            socket.soTimeout = connectTimeoutMs
            val out = socket.getOutputStream()
            out.write(SoulseekProtocol.encodePierceFireWall(msg.token))
            out.flush()

            when (msg.type) {
                "P" -> {
                    socket.soTimeout = socketReadTimeoutMs
                    val input = BufferedInputStream(socket.getInputStream())
                    val conn = PeerConnection(msg.username, socket, input, out)
                    if (msg.username.isNotEmpty()) {
                        session.registerPeer(conn)
                    }
                    handedOff = true
                    session.scope.launch { peerReadLoop(session, conn) }
                }
                "F" -> {
                    socket.soTimeout = socketReadTimeoutMs
                    // Use raw InputStream so no file payload bytes are buffered ahead of handoff!
                    val transferToken = SoulseekProtocol.decodeFileTransferInit(socket.getInputStream())
                    handedOff = deliverFileSocket(session, msg.username, transferToken, socket, null)
                }
                else -> Unit
            }
        } catch (_: Throwable) {
            // Failed and refused destinations produce the same silent server-visible result.
        } finally {
            if (!handedOff) {
                session.untrackAndClose(socket)
            }
        }
    }

    private fun deliverFileSocket(
        session: Session,
        username: String,
        transferToken: Int,
        socket: Socket,
        bufferedInput: BufferedInputStream?,
    ): Boolean {
        val exactKey = PendingTransferKey(normalizeUsernameKey(username), transferToken)
        val pending = session.pendingFileTransfers.remove(exactKey)
            ?: return false

        // Note: For inbound PeerInit("F"), bufferedInput may have read-ahead bytes if the peer sent
        // data immediately after FileTransferInit; however per protocol the uploader waits for our
        // FileOffset before streaming file bytes, so the stream is cleanly aligned right after FileTransferInit.
        val wrapped = if (bufferedInput != null) BufferedStreamSocket(socket, bufferedInput) else socket
        return pending.deliver(wrapped)
    }

    private suspend fun getOrConnectPeer(session: Session, username: String): PeerConnection {
        val userKey = normalizeUsernameKey(username)
        session.peerConnections[userKey]?.takeIf { it.isOpen() }?.let { session.promotePeer(it); return it }

        // 1. Try direct outbound via GetPeerAddress + PeerInit("P").
        val addrDeferred = CompletableDeferred<ServerMessage.PeerAddress>()
        session.peerAddressWaiters[userKey] = addrDeferred
        val address = try {
            session.sendServer(SoulseekProtocol.encodeGetPeerAddress(username))
            withTimeoutOrNull(minOf(connectTimeoutMs.toLong(), 8_000L)) { addrDeferred.await() }
        } finally {
            session.peerAddressWaiters.remove(userKey, addrDeferred)
        }

        if (address != null && isPeerAddressAllowed(address.ip, address.port)) {
            val direct = tryDirectPeerConnect(session, username, address.ip, address.port)
            if (direct != null) return direct
        }

        // Check if peer connected to us in the meantime.
        session.peerConnections[userKey]?.takeIf { it.isOpen() }?.let { session.promotePeer(it); return it }

        // 2. Indirect fallback via ConnectToPeer("P") -> peer connects inbound with PierceFireWall(token).
        val token = nextToken()
        val waiter = CompletableDeferred<PeerConnection>()
        session.peerConnectUsernames[token] = username
        session.peerConnectWaiters[token] = waiter
        try {
            session.sendServer(SoulseekProtocol.encodeConnectToPeer(token, username, "P"))
            val indirect = withTimeoutOrNull(connectTimeoutMs.toLong()) { waiter.await() }
            if (indirect != null) return indirect
        } catch (_: SoulseekException) {
            // Fall through to final cached check / error.
        } finally {
            session.peerConnectWaiters.remove(token, waiter)
            session.peerConnectUsernames.remove(token)
        }

        session.peerConnections[userKey]?.takeIf { it.isOpen() }?.let { session.promotePeer(it); return it }
        throw SoulseekException("Could not connect to peer $username.")
    }

    private fun tryDirectPeerConnect(
        session: Session,
        username: String,
        ip: String,
        port: Int,
    ): PeerConnection? {
        val socket = Socket()
        if (!session.trackSocket(socket, ip, download = true)) return null
        return try {
            socket.connect(InetSocketAddress(ip, port), minOf(connectTimeoutMs, 4_000))
            socket.soTimeout = socketReadTimeoutMs
            val out = socket.getOutputStream()
            out.write(SoulseekProtocol.encodePeerInit(session.credentials.username, "P", 0))
            out.flush()
            val input = BufferedInputStream(socket.getInputStream())
            val conn = PeerConnection(username, socket, input, out)
            session.registerPeer(conn)
            session.scope.launch { peerReadLoop(session, conn) }
            conn
        } catch (_: Throwable) {
            session.untrackAndClose(socket)
            null
        }
    }

    private suspend fun peerReadLoop(session: Session, conn: PeerConnection) {
        try {
            while (session.isAlive() && conn.isOpen() && session.hasActivity(conn.username, "P")) {
                val frame = try { SoulseekProtocol.readFrame(conn.input, maxControlBytes = 16 * 1024) }
                    catch (_: SoulseekIdleTimeoutException) {
                        if (session.hasPendingDownload(conn.username)) continue else break
                    }
                when (val msg = SoulseekProtocol.decodePeerMessage(frame) { session.searches.containsKey(it) }) {
                    is PeerMessage.FileSearchResponse -> {
                        val active = session.searches[msg.response.token]
                        if (active != null) {
                            if (!active.responses.add(conn.username, msg.response)) {
                                if (!session.hasPendingDownload(conn.username)) return else continue
                            }
                            if (active.firstAudioAtMs.get() == 0L &&
                                msg.response.files.any { SoulseekGrouping.isAudioFile(it.remotePath) }
                            ) {
                                active.firstAudioAtMs.compareAndSet(0L, System.currentTimeMillis())
                            }
                            active.signal.trySend(Unit)
                        }
                        if (!session.hasPendingDownload(conn.username)) return
                    }
                    is PeerMessage.PlaceInQueueResponse -> {
                        findMatchingWaiter(session, conn.username, msg.filePath)?.let { w ->
                            w.onStatus("Queued with peer (#${msg.place})")
                        }
                    }
                    is PeerMessage.UploadDenied -> {
                        findMatchingWaiter(session, conn.username, msg.filePath)?.transferReady
                            ?.completeExceptionally(SoulseekTransferDeniedException(msg.reason))
                    }
                    is PeerMessage.UploadFailed -> {
                        findMatchingWaiter(session, conn.username, msg.filePath)?.transferReady
                            ?.completeExceptionally(SoulseekException("Peer reported transfer failed."))
                    }
                    is PeerMessage.TransferRequest -> {
                        if (msg.direction == SoulseekProtocol.DIRECTION_UPLOAD) {
                            findMatchingWaiter(session, conn.username, msg.filePath)?.transferReady
                                ?.complete(ReceivedTransferRequest(conn, msg))
                        }
                    }
                    else -> Unit
                }
            }
        } catch (_: Throwable) {
            // Peer disconnected or sent malformed frame.
        } finally {
            if (conn.username.isNotEmpty()) {
                session.peerConnections.remove(normalizeUsernameKey(conn.username), conn)
            }
            conn.close()
            session.untrackAndClose(conn.socket)
        }
    }

    private fun findMatchingWaiter(
        session: Session,
        username: String,
        filePath: String,
    ): DownloadWaiter? {
        val list = session.downloadWaiters[normalizeUsernameKey(username)] ?: return null
        val targetNorm = normalizePeerPath(filePath)
        return list.firstOrNull { it.remotePath == filePath }
            ?: list.firstOrNull { normalizePeerPath(it.remotePath).equals(targetNorm, ignoreCase = true) }
    }

    private fun normalizeUsernameKey(username: String): String =
        username.lowercase(Locale.ROOT)

    private fun normalizePeerPath(path: String): String =
        path.replace('/', '\\').trim()

    private fun computeResumeOffset(partFile: File, fileSize: Long): Long {
        if (!partFile.isFile) return 0L
        val length = partFile.length()
        return when {
            length in 1L until fileSize -> length
            length > fileSize -> {
                RandomAccessFile(partFile, "rw").use { it.setLength(0L) }
                0L
            }
            else -> 0L
        }
    }

    private suspend fun streamFileFromPeer(
        session: Session,
        socket: Socket,
        partFile: File,
        resumeOffset: Long,
        fileSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) runCatching { socket.close() }
        }
        try {
            socket.use { sock ->
                sock.soTimeout = socketReadTimeoutMs
                val out = sock.getOutputStream()
                out.write(SoulseekProtocol.encodeFileOffset(resumeOffset))
                out.flush()

                val input = sock.getInputStream()
                var writtenTotal = resumeOffset
                onProgress(writtenTotal, fileSize)

                FileOutputStream(partFile, resumeOffset > 0L).use { fileOut ->
                    val buffer = ByteArray(32 * 1024)
                    while (writtenTotal < fileSize) {
                        currentCoroutineContext().ensureActive()
                        val toRead = minOf(buffer.size.toLong(), fileSize - writtenTotal).toInt()
                        val read = input.read(buffer, 0, toRead)
                        if (read == -1) {
                            throw SoulseekException("Peer closed file stream early ($writtenTotal/$fileSize bytes).")
                        }
                        fileOut.write(buffer, 0, read)
                        writtenTotal += read
                        onProgress(writtenTotal, fileSize)
                    }
                    fileOut.flush()
                }
                if (writtenTotal != fileSize) {
                    throw SoulseekException("Incomplete Soulseek download ($writtenTotal/$fileSize bytes).")
                }
            }
        } finally {
            cancelHandle?.dispose()
            session.untrackAndClose(socket)
        }
    }

    internal fun isPeerAddressAllowed(ip: String, port: Int): Boolean {
        if (port !in 1..65535) return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            if (parts[i].isEmpty() || parts[i].length > 3 || parts[i].any { !it.isDigit() } || (parts[i].length > 1 && parts[i][0] == '0')) return false
            val v = parts[i].toIntOrNull() ?: return false
            if (v !in 0..255) return false
            octets[i] = v
        }
        // Reject 0.0.0.0/8 (unspecified) and multicast/reserved >= 224.
        if (octets[0] == 0 || octets[0] >= 224) return false
        // Reject loopback 127.0.0.0/8 unless explicitly enabled (for localhost tests).
        if (octets[0] == 127 && !allowLoopbackPeers) return false
        if (octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) || (octets[0] == 169 && octets[1] == 254) ||
            (octets[0] == 100 && octets[1] in 64..127) || (octets[0] == 192 && octets[1] == 0 && octets[2] == 0) ||
            (octets[0] == 198 && octets[1] in 18..19) ||
            (octets[0] == 192 && octets[1] == 0 && octets[2] == 2) ||
            (octets[0] == 192 && octets[1] == 88 && octets[2] == 99) ||
            (octets[0] == 198 && octets[1] == 51 && octets[2] == 100) ||
            (octets[0] == 203 && octets[1] == 0 && octets[2] == 113)) return false
        if (!(allowLoopbackPeers && octets[0] == 127) && runCatching { ip in localAddresses() }.getOrDefault(true)) return false
        return true
    }

    private data class PendingTransferKey(val usernameKey: String, val token: Int)

    private data class ReceivedTransferRequest(
        val connection: PeerConnection,
        val request: PeerMessage.TransferRequest,
    )

    private class PendingFileTransfer {
        val deferred = CompletableDeferred<Socket>()
        private val deliveredSocket = AtomicReference<Socket?>(null)

        fun deliver(socket: Socket): Boolean {
            deliveredSocket.set(socket)
            if (deferred.complete(socket)) return true
            deliveredSocket.set(null)
            return false
        }

        fun fail(error: Throwable) {
            deferred.completeExceptionally(error)
            closeIfDelivered()
        }

        fun closeIfDelivered() {
            deliveredSocket.getAndSet(null)?.let { sock ->
                if (!sock.isClosed) runCatching { sock.close() }
            }
        }
    }

    private class ActiveSearch {
        val responses = SoulseekSearchBudget()
        val firstAudioAtMs = AtomicLong(0L)
        val signal = Channel<Unit>(Channel.CONFLATED)
    }

    private class DownloadWaiter(
        val remotePath: String,
        val onStatus: (String) -> Unit,
    ) {
        val transferReady = CompletableDeferred<ReceivedTransferRequest>()
    }

    private class PeerConnection(
        val username: String,
        val socket: Socket,
        val input: InputStream,
        private val out: OutputStream,
    ) {
        private val writeLock = Any()

        fun isOpen(): Boolean = !socket.isClosed && socket.isConnected

        fun send(bytes: ByteArray) = synchronized(writeLock) {
            out.write(bytes)
            out.flush()
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    private class Session(
        val credentials: SoulseekCredentials,
        val serverSocket: Socket,
        val serverInput: InputStream,
        private val serverOut: OutputStream,
        val listenSocket: ServerSocket,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> close() })
        val connectionTasks = Semaphore(SoulseekLimits.MAX_CONNECTIONS)
        val peerAdmission = SoulseekPeerAdmission()
        private val socketBudget = SoulseekConnectionBudget<Socket>()
        val searches = ConcurrentHashMap<Int, ActiveSearch>()
        val peerAddressWaiters = ConcurrentHashMap<String, CompletableDeferred<ServerMessage.PeerAddress>>()
        val peerConnections = ConcurrentHashMap<String, PeerConnection>()
        val peerConnectWaiters = ConcurrentHashMap<Int, CompletableDeferred<PeerConnection>>()
        val peerConnectUsernames = ConcurrentHashMap<Int, String>()
        val downloadWaiters = ConcurrentHashMap<String, CopyOnWriteArrayList<DownloadWaiter>>()
        val pendingFileTransfers = ConcurrentHashMap<PendingTransferKey, PendingFileTransfer>()
        private val trackedSockets = CopyOnWriteArrayList<Socket>()
        private val serverWriteLock = Any()
        private val closed = AtomicBoolean(false)

        fun isAlive(): Boolean = !closed.get() && !serverSocket.isClosed && serverSocket.isConnected

        fun sendServer(bytes: ByteArray) = synchronized(serverWriteLock) {
            if (closed.get()) throw SoulseekException("Soulseek session is closed.")
            serverOut.write(bytes)
            serverOut.flush()
        }

        fun hasPendingDownload(username: String): Boolean {
            val key = username.trim().lowercase(Locale.ROOT)
            return !downloadWaiters[key].isNullOrEmpty() || pendingFileTransfers.keys.any { it.usernameKey == key }
        }

        fun hasActivity(username: String, type: String): Boolean {
            val downloading = hasPendingDownload(username)
            return (type == "P" && (searches.isNotEmpty() || downloading || peerConnectUsernames.values.any { it.equals(username, true) })) ||
                (type == "F" && downloading)
        }

        fun closeInactivePeers() {
            peerConnections.forEach { (key, connection) ->
                if ((!hasActivity(connection.username, "P") || !socketBudget.priority(connection.socket, hasPendingDownload(connection.username))) &&
                    peerConnections.remove(key, connection)) untrackAndClose(connection.socket)
            }
        }

        fun promotePeer(connection: PeerConnection) { socketBudget.priority(connection.socket, true) }

        fun registerPeer(connection: PeerConnection) {
            if (!socketBudget.priority(connection.socket, hasPendingDownload(connection.username))) {
                untrackAndClose(connection.socket)
                return
            }
            val key = connection.username.trim().lowercase(Locale.ROOT)
            peerConnections.put(key, connection)?.takeIf { it !== connection }?.let { untrackAndClose(it.socket) }
        }

        @Synchronized fun trackSocket(socket: Socket, address: String = socket.inetAddress?.hostAddress.orEmpty(), download: Boolean = false): Boolean {
            trackedSockets.filter { it.isClosed }.forEach { untrackAndClose(it) }
            if (!closed.get()) {
                while (!socketBudget.acquire(socket, address, download)) {
                    if (!download) { runCatching { socket.close() }; return false }
                    val victim = socketBudget.searchVictim(address) ?: run { runCatching { socket.close() }; return false }
                    untrackAndClose(victim)
                }
                trackedSockets.add(socket)
                return true
            }
            runCatching { socket.close() }
            return false
        }

        fun untrackAndClose(socket: Socket) {
            val original = (socket as? BufferedStreamSocket)?.delegate ?: socket
            socketBudget.release(original)
            trackedSockets.remove(original)
            runCatching { original.close() }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            scope.cancel()
            runCatching { listenSocket.close() }
            runCatching { serverSocket.close() }
            trackedSockets.forEach { runCatching { it.close() } }
            trackedSockets.clear()
            socketBudget.clear()
            peerConnections.values.forEach { it.close() }
            peerConnections.clear()
            val err = SoulseekException("Soulseek session closed.")
            peerAddressWaiters.values.forEach { it.completeExceptionally(err) }
            peerAddressWaiters.clear()
            peerConnectWaiters.values.forEach { it.completeExceptionally(err) }
            peerConnectWaiters.clear()
            peerConnectUsernames.clear()
            downloadWaiters.values.forEach { list -> list.forEach { it.transferReady.completeExceptionally(err) } }
            downloadWaiters.clear()
            pendingFileTransfers.values.forEach { it.fail(err) }
            pendingFileTransfers.clear()
            searches.values.forEach { it.signal.close() }
            searches.clear()
        }
    }

    /** Wraps a socket whose InputStream already has a BufferedInputStream reader attached. */
    private class BufferedStreamSocket(
        val delegate: Socket,
        private val bufferedInput: InputStream,
    ) : Socket() {
        override fun getInputStream(): InputStream = bufferedInput
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun setSoTimeout(timeout: Int) {
            delegate.soTimeout = timeout
        }

        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun isClosed(): Boolean = delegate.isClosed
        override fun isConnected(): Boolean = delegate.isConnected
        override fun close() = delegate.close()
    }
}
