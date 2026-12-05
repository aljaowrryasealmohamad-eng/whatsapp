package com.alaseelpro.amani.windows

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

internal class HttpRelayTransport(
    private val endpointUrl: String,
    private val transportToken: String,
    private val channelId: String
) {
    private val gson = Gson()

    fun testConnection(): String {
        val response = post(mapOf("token" to transportToken, "channelId" to channelId, "action" to "PING"))
        require(response.get("ok")?.asBoolean == true) {
            response.get("error")?.asString ?: "رفضت النقطة الرئيسية اختبار الاتصال"
        }
        val pointCode = response.get("pointCode")?.asString.orEmpty()
        require(pointCode == "P01") { "استجاب جهاز غير متوقع بدلاً من النقطة الرئيسية P01" }
        return pointCode
    }

    fun pushEnvelopes(envelopes: List<EncryptedEnvelope>): Boolean {
        if (envelopes.isEmpty()) return true
        val response = post(
            mapOf("token" to transportToken, "channelId" to channelId,
                "action" to "PUSH_ENVELOPES", "envelopes" to envelopes)
        )
        require(response.get("ok")?.asBoolean == true) {
            response.get("error")?.asString ?: "رفضت النقطة الرئيسية استقبال حزمة المزامنة"
        }
        return true
    }

    fun pullPendingEnvelopes(receiverPointCode: String): List<EncryptedEnvelope> {
        val response = post(
            mapOf("token" to transportToken, "channelId" to channelId,
                "action" to "PULL_ENVELOPES", "receiverPointCode" to receiverPointCode)
        )
        require(response.get("ok")?.asBoolean == true) {
            response.get("error")?.asString ?: "رفضت النقطة الرئيسية طلب المزامنة"
        }
        val type = object : TypeToken<List<EncryptedEnvelope>>() {}.type
        return gson.fromJson(response.get("envelopes"), type) ?: emptyList()
    }

    fun acknowledgeEnvelopes(ids: List<String>): Boolean {
        if (ids.isEmpty()) return true
        val response = post(
            mapOf("token" to transportToken, "channelId" to channelId,
                "action" to "ACK_ENVELOPES", "envelopeIds" to ids)
        )
        require(response.get("ok")?.asBoolean == true) {
            response.get("error")?.asString ?: "رفضت النقطة الرئيسية تأكيد استلام الحزم"
        }
        return true
    }

    private fun post(payload: Any): JsonObject {
        val url = URL(endpointUrl)
        require(url.protocol == "http" || url.protocol == "https") { "Unsupported transport protocol" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Connection", "close")
        }
        try {
            val bytes = gson.toJson(payload).toByteArray(StandardCharsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            require(status in 200..299) { "فشل اتصال النقل: HTTP $status $raw" }
            return gson.fromJson(raw, JsonObject::class.java)
                ?: error("استجابة النقطة الرئيسية ليست JSON صالحاً")
        } finally {
            connection.disconnect()
        }
    }
}
