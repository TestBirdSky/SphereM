package com.sphere.shortvideos.data.own

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness
import com.google.gson.reflect.TypeToken
import okio.ByteString.Companion.decodeBase64
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import kotlin.math.abs

internal object OwnResponse {
    const val KEY_HEADER = "X-Epres-Kpriva"
    private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()
    private val arrayFields = setOf(
        "laspe", "scopy", "fbank", "skne", "esto", "psha", "gwor", "tburn", "tfigur", "tbrus",
    )
    private val objectFields = setOf("bday", "ccoll", "eclai")
    private val numberFields = setOf(
        "tvehic", "tlong", "pexci", "pres", "evalu", "Ewalk", "cinst", "edrag", "Benter",
        "Wclas", "Hshift", "Dislan", "srub", "sscore", "snews",
    )

    fun <T : Any> decode(
        body: String,
        responseKey: String?,
        secret: String,
        type: TypeToken<T>,
        onDecoded: ((String) -> Unit)? = null,
    ): OwnResult<T> {
        val json = try {
            decrypt(body, responseKey, secret)
        } catch (error: IllegalArgumentException) {
            return OwnResult.Failure(OwnResult.Kind.DECRYPTION, cause = error)
        } catch (error: CharacterCodingException) {
            return OwnResult.Failure(OwnResult.Kind.DECRYPTION, cause = error)
        }
        onDecoded?.invoke(json)

        return try {
            val envelope = gson.fromJson(json, JsonObject::class.java)
                ?: throw JsonParseException("Missing C155 response envelope")
            val status = envelope.get("sshelt").primitiveText()?.toIntOrNull()
                ?: throw JsonParseException("Invalid C155 response status")
            val message = envelope.get("maccou").primitiveText()
            if (status != 1) {
                OwnResult.Failure(OwnResult.Kind.API, code = status, message = message)
            } else {
                val payload = envelope.get("dlay")
                val hasArrayPayload = payload?.isJsonArray == true && type.rawType == List::class.java
                val data = if (hasArrayPayload || !payload.isEmptyValue()) {
                    gson.fromJson(normalize(payload), type)
                } else {
                    null
                }
                OwnResult.Success(data, message)
            }
        } catch (error: JsonParseException) {
            OwnResult.Failure(OwnResult.Kind.PARSING, cause = error)
        }
    }

    private fun decrypt(body: String, responseKey: String?, secret: String): String {
        require(!responseKey.isNullOrBlank()) { "Missing $KEY_HEADER" }
        require(body.isNotBlank()) { "Empty encrypted response" }
        val bytes = requireNotNull(body.decodeBase64()) { "Invalid Base64 response" }.toByteArray()
        // Widen the signed hash before taking its eight little-endian bytes.
        val mask = ByteBuffer.allocate(Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(fnv32(responseKey + secret).toLong()).array()
        for (index in bytes.indices) {
            bytes[index] = (bytes[index].toInt() xor mask[index % mask.size].toInt()).toByte()
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun fnv32(text: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (character in text) {
            hash = (hash xor character.code) * 0x01000193
        }
        // The service uses a final mixing step with signed 32-bit arithmetic.
        hash *= 1 + (1 shl 13)
        hash = hash xor (hash shr 7)
        hash *= 1 + (1 shl 3)
        hash = hash xor (hash shr 17)
        return abs(hash * (1 + (1 shl 5)))
    }

    /** C155 uses null, [], and "" interchangeably for empty fields. */
    private fun normalize(value: JsonElement): JsonElement = when {
        value.isJsonObject -> value.asJsonObject.apply {
            for (field in entrySet()) {
                val (key, child) = field
                field.setValue(when {
                    key in arrayFields -> if (child.isEmptyValue()) JsonArray() else normalize(child)
                    key in objectFields || key in numberFields ->
                        if (child.isEmptyValue()) JsonNull.INSTANCE else normalize(child)
                    child.isJsonArray && child.asJsonArray.size() == 0 -> JsonNull.INSTANCE
                    else -> child
                })
            }
        }
        value.isJsonArray -> JsonArray().apply {
            for (item in value.asJsonArray) {
                if (!item.isEmptyValue()) add(normalize(item))
            }
        }
        else -> value
    }

    private fun JsonElement?.primitiveText(): String? =
        this?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonElement?.isEmptyValue(): Boolean = when {
        this == null || isJsonNull -> true
        isJsonArray -> asJsonArray.size() == 0
        isJsonPrimitive && asJsonPrimitive.isString -> asString.isEmpty()
        else -> false
    }
}
