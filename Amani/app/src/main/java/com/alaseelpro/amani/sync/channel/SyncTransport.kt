package com.alaseelpro.amani.sync.channel

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

interface SyncTransport {
    suspend fun pushEnvelopes(envelopes: List<EncryptedEnvelope>): Boolean
    suspend fun pullPendingEnvelopes(receiverPointCode: String): List<EncryptedEnvelope>
    suspend fun acknowledgeEnvelopes(envelopeIds: List<String>): Boolean
}

class HttpRelayTransport(
    private val endpointUrl: String,
    private val transportToken: String,
    private val channelId: String
) : SyncTransport {

    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun pushEnvelopes(envelopes: List<EncryptedEnvelope>): Boolean {
        if (envelopes.isEmpty()) return true
        val res = post(
            mapOf(
                "token" to transportToken,
                "channelId" to channelId,
                "action" to "PUSH_ENVELOPES",
                "envelopes" to envelopes
            )
        )
        check(res.get("ok")?.asBoolean == true) {
            res.get("error")?.asString ?: "رفضت النقطة الرئيسية استقبال حزمة المزامنة"
        }
        return true
    }

    override suspend fun pullPendingEnvelopes(receiverPointCode: String): List<EncryptedEnvelope> {
        val res = post(
            mapOf(
                "token" to transportToken,
                "channelId" to channelId,
                "action" to "PULL_ENVELOPES",
                "receiverPointCode" to receiverPointCode
            )
        )
        check(res.get("ok")?.asBoolean == true) { res.get("error")?.asString ?: "Direct sync pull was rejected" }
        val listType = object : TypeToken<List<EncryptedEnvelope>>() {}.type
        return gson.fromJson<List<EncryptedEnvelope>>(res.get("envelopes"), listType) ?: emptyList()
    }

    override suspend fun acknowledgeEnvelopes(envelopeIds: List<String>): Boolean {
        if (envelopeIds.isEmpty()) return true
        val res = post(
            mapOf(
                "token" to transportToken,
                "channelId" to channelId,
                "action" to "ACK_ENVELOPES",
                "envelopeIds" to envelopeIds
            )
        )
        check(res.get("ok")?.asBoolean == true) {
            res.get("error")?.asString ?: "رفضت النقطة الرئيسية تأكيد استلام الحزم"
        }
        return true
    }

    suspend fun testConnection(): String {
        val response = post(mapOf("token" to transportToken, "channelId" to channelId, "action" to "PING"))
        check(response.get("ok")?.asBoolean == true) {
            response.get("error")?.asString ?: "رفضت النقطة الرئيسية اختبار الاتصال"
        }
        val pointCode = response.get("pointCode")?.asString.orEmpty()
        check(pointCode == "P01") { "استجاب جهاز غير متوقع بدلاً من النقطة الرئيسية P01" }
        return pointCode
    }

    private suspend fun post(body: Map<String, Any?>): JsonObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(endpointUrl)
            .header("Connection", "close")
            .post(gson.toJson(body).toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) error("فشل اتصال النقل: HTTP ${response.code}")
            val raw = response.body?.string() ?: error("استجابة الرئيسي فارغة")
            gson.fromJson(raw, JsonObject::class.java) ?: error("استجابة الرئيسي ليست JSON صالحاً")
        }
    }
}
