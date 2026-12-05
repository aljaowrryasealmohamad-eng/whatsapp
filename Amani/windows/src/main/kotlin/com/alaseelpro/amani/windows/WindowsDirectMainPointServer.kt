package com.alaseelpro.amani.windows

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal class WindowsDirectMainPointServer(
    private val repository: WindowsPosRepository,
    private val scope: CoroutineScope,
    private val port: Int = 8765
) {
    private val gson = Gson()
    private val running = AtomicBoolean(false)
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptJob: Job? = null
    val boundPort: Int get() = socket?.localPort ?: port

    fun start(): String {
        if (running.get()) return "الخادم يعمل بالفعل على المنفذ $port"
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress("0.0.0.0", port))
        socket = server
        running.set(true)
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive && running.get()) {
                    val client = server.accept()
                    launch(Dispatchers.IO) { handleClient(client) }
                }
            } catch (error: Exception) {
                if (running.get()) throw error
            } finally {
                running.set(false)
                runCatching { server.close() }
                if (socket === server) socket = null
            }
        }
        return "الخادم نشط على 0.0.0.0:$port"
    }

    fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        acceptJob?.cancel()
        acceptJob = null
    }

    private fun handleClient(client: Socket) {
        client.use { peer ->
            peer.soTimeout = 30_000
            val body = readBody(peer)
            val response = runCatching { process(JsonParser.parseString(body).asJsonObject) }
                .getOrElse { error ->
                    JsonObject().apply {
                        addProperty("ok", false)
                        addProperty("error", error.message ?: "Invalid request")
                    }
                }
            val bytes = gson.toJson(response).toByteArray(StandardCharsets.UTF_8)
            val headers = (
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(StandardCharsets.US_ASCII)
            peer.getOutputStream().use { output ->
                output.write(headers)
                output.write(bytes)
                output.flush()
            }
        }
    }

    private fun readBody(socket: Socket): String {
        val input = BufferedInputStream(socket.getInputStream())
        fun readLine(): String {
            val out = ByteArrayOutputStream()
            var previous = -1
            while (true) {
                val current = input.read()
                require(current >= 0) { "Incomplete HTTP request" }
                if (previous == 13 && current == 10) break
                if (previous >= 0) out.write(previous)
                previous = current
                require(out.size() < 16_384) { "HTTP header is too large" }
            }
            return out.toString(StandardCharsets.US_ASCII.name())
        }
        require(readLine().startsWith("POST ")) { "Only HTTP POST is supported" }
        var contentLength = -1
        while (true) {
            val header = readLine()
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = header.substringAfter(':').trim().toIntOrNull() ?: -1
            }
        }
        require(contentLength in 1..10_000_000) { "Invalid HTTP content length" }
        val body = ByteArray(contentLength)
        var offset = 0
        while (offset < body.size) {
            val read = input.read(body, offset, body.size - offset)
            require(read > 0) { "Incomplete HTTP body" }
            offset += read
        }
        return String(body, StandardCharsets.UTF_8)
    }

    private fun process(request: JsonObject): JsonObject {
        val settings = repository.settings()
        require(settings["isMainPoint"].asIntValue() == 1 && settings["pointCode"].toString() == "P01") {
            "هذا الجهاز ليس النقطة الرئيسية P01"
        }
        val expectedToken = settings["transportToken"]?.toString().orEmpty()
        val suppliedToken = request.get("token")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
        require(expectedToken.isNotBlank() && MessageDigest.isEqual(
            suppliedToken.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8)
        )) { "Invalid transport token" }
        require(request.get("channelId")?.asString == settings["channelId"]?.toString() &&
            settings["channelId"].toString().isNotBlank()) { "Invalid channel" }

        return when (request.get("action")?.asString.orEmpty()) {
            "PING" -> JsonObject().apply { addProperty("ok", true); addProperty("pointCode", "P01") }
            "PUSH_ENVELOPES" -> {
                val envelopes = request.getAsJsonArray("envelopes") ?: error("Missing envelopes")
                envelopes.forEach { element ->
                    val envelope = gson.fromJson(element, EncryptedEnvelope::class.java)
                    acceptEnvelope(envelope, settings["channelId"].toString(), settings["channelMasterKey"].toString())
                }
                JsonObject().apply { addProperty("ok", true) }
            }
            "PULL_ENVELOPES" -> {
                val receiver = request.get("receiverPointCode")?.asString.orEmpty()
                require(receiver.startsWith("P") && receiver != "P01") { "Invalid receiver point code" }
                val branch = repository.activeBranch(receiver) ?: error("Branch is not registered or inactive")
                val packet = repository.buildMasterSnapshot(receiver, branch["allowPurchases"].asIntValue() == 1)
                val aad = PairingCode.aad(settings["channelId"].toString(), packet.senderPointCode, packet.targetPointCode, packet.packetId)
                val (iv, cipherText) = AesGcmCrypto.encrypt(gson.toJson(packet), settings["channelMasterKey"].toString(), aad)
                val envelope = EncryptedEnvelope(
                    envelopeId = packet.packetId,
                    channelId = settings["channelId"].toString(),
                    senderPointCode = packet.senderPointCode,
                    targetPointCode = packet.targetPointCode,
                    ivBase64 = iv,
                    cipherTextBase64 = cipherText
                )
                repository.updateBranchLastSync(receiver)
                JsonObject().apply {
                    addProperty("ok", true)
                    add("envelopes", gson.toJsonTree(listOf(envelope)))
                }
            }
            "ACK_ENVELOPES" -> JsonObject().apply { addProperty("ok", true) }
            else -> JsonObject().apply { addProperty("ok", false); addProperty("error", "Unsupported action") }
        }
    }

    private fun acceptEnvelope(envelope: EncryptedEnvelope, channelId: String, masterKey: String) {
        require(envelope.channelId == channelId) { "Envelope channel mismatch" }
        require(envelope.targetPointCode == "P01") { "Envelope target mismatch" }
        require(envelope.senderPointCode.startsWith("P") && envelope.senderPointCode != "P01") {
            "Invalid sender point code"
        }
        val branch = repository.activeBranch(envelope.senderPointCode)
            ?: error("Sender branch is not registered or active")
        val aad = PairingCode.aad(
            envelope.channelId, envelope.senderPointCode, envelope.targetPointCode, envelope.envelopeId
        )
        val plain = AesGcmCrypto.decrypt(envelope.cipherTextBase64, envelope.ivBase64, masterKey, aad)
        val packet = gson.fromJson(plain, SyncPacket::class.java)
        require(packet.packetId == envelope.envelopeId &&
            packet.senderPointCode == envelope.senderPointCode &&
            packet.targetPointCode == envelope.targetPointCode) { "Encrypted packet identity mismatch" }
        repository.acceptPacket(packet, branch)
        repository.updateBranchLastSync(envelope.senderPointCode)
    }
}

private fun Any?.asIntValue(): Int = (this as? Number)?.toInt() ?: this?.toString()?.toIntOrNull() ?: 0
