package com.turing.rider.social

import org.json.JSONObject

data class ChatPacket(val id: String, val from: String, val name: String, val text: String, val ts: Long) {

    fun toJson(): String = JSONObject()
        .put("i", id).put("f", from).put("n", name).put("m", text).put("t", ts)
        .toString()

    companion object {
        private val ID_RE = Regex("[A-Za-z0-9_-]{8,40}")

        fun parse(json: String): ChatPacket? = try {
            val o = JSONObject(json)
            val id = o.getString("i")
            val from = o.getString("f")
            if (!ID_RE.matches(id) || !ID_RE.matches(from)) null
            else ChatPacket(id, from, o.optString("n").take(24), o.getString("m"), o.optLong("t"))
        } catch (_: Exception) {
            null
        }

        fun parse(bytes: ByteArray): ChatPacket? = parse(String(bytes, Charsets.UTF_8))
    }
}
