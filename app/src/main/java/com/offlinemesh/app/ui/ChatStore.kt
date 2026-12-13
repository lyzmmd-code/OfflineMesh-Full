package com.offlinemesh.app.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val isMine: Boolean,
    val text: String,
    val thumbPath: String?,
    val fullUri: String?,
    val isImage: Boolean,
    val timestamp: Long,
    val status: String = "sent" // "pending", "sent", "delivered"
)

data class ChatThreadSummary(
    val address: String,
    val name: String,
    val lastMessage: String,
    val lastTimestamp: Long,
    val unreadCount: Int,
    val hops: Int
)

object ChatStore {
    private const val PREFS_NAME = "offlinemesh_chats_db"
    private const val KEY_CHATS_INDEX = "chats_index"
    private const val KEY_SEEN_IDS = "seen_packet_ids"
    private const val KEY_RELAY_BOX = "relay_outbox"
    private const val KEY_MY_ADDR = "my_bt_address"

    @Synchronized
    fun getMyAddress(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var addr = prefs.getString(KEY_MY_ADDR, "") ?: ""
        if (addr.isBlank()) {
            addr = "NODE_${UUID.randomUUID().toString().take(8)}"
            prefs.edit().putString(KEY_MY_ADDR, addr).apply()
        }
        return addr
    }

    @Synchronized
    fun saveMyAddress(context: Context, realAddress: String) {
        if (realAddress.isBlank() || realAddress == "02:00:00:00:00:00") return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_MY_ADDR, realAddress).apply()
    }

    @Synchronized
    fun hasSeenPacket(context: Context, packetId: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_SEEN_IDS, "[]") ?: "[]")
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == packetId) return true
        }
        arr.put(packetId)
        val trimmed = JSONArray()
        val start = (arr.length() - 300).coerceAtLeast(0)
        for (i in start until arr.length()) trimmed.put(arr.getString(i))
        prefs.edit().putString(KEY_SEEN_IDS, trimmed.toString()).apply()
        return false
    }

    @Synchronized
    fun ensureContact(context: Context, address: String, name: String, hops: Int = 1) {
        if (address.isBlank() || address == "MESH_ALL" || address == getMyAddress(context)) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address)
        if (existing == null) {
            val item = JSONObject().apply {
                put("name", name)
                put("lastMessage", "ابدأ المحادثة الآن...")
                put("lastTimestamp", System.currentTimeMillis())
                put("unreadCount", 0)
                put("hops", hops)
            }
            indexObj.put(address, item)
        } else {
            if (name.isNotBlank() && name != "جهاز" && name != address) {
                existing.put("name", name)
            }
            existing.put("hops", hops)
            indexObj.put(address, existing)
        }
        prefs.edit().putString(KEY_CHATS_INDEX, indexObj.toString()).apply()
    }

    @Synchronized
    fun addMessage(
        context: Context,
        address: String,
        name: String,
        msg: ChatMessage,
        markUnread: Boolean
    ) {
        if (address.isBlank() || address == "MESH_ALL") return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val msgKey = "msgs_$address"
        val arr = JSONArray(prefs.getString(msgKey, "[]") ?: "[]")

        val msgJson = JSONObject().apply {
            put("id", msg.id)
            put("isMine", msg.isMine)
            put("text", msg.text)
            put("thumbPath", msg.thumbPath ?: "")
            put("fullUri", msg.fullUri ?: "")
            put("isImage", msg.isImage)
            put("timestamp", msg.timestamp)
            put("status", msg.status)
        }
        arr.put(msgJson)

        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address)
        val oldName = existing?.optString("name", "") ?: ""
        val finalName = if (name.isNotBlank() && name != "جهاز" && name != address) name
                        else if (oldName.isNotBlank()) oldName else address
        val oldUnread = existing?.optInt("unreadCount", 0) ?: 0
        val newUnread = if (markUnread) oldUnread + 1 else oldUnread
        val hops = existing?.optInt("hops", 1) ?: 1

        val preview = if (msg.isMine && msg.status == "pending") "🕒 ${msg.text}" else msg.text
        val summaryJson = JSONObject().apply {
            put("name", finalName)
            put("lastMessage", preview)
            put("lastTimestamp", msg.timestamp)
            put("unreadCount", newUnread)
            put("hops", hops)
        }
        indexObj.put(address, summaryJson)

        prefs.edit()
            .putString(msgKey, arr.toString())
            .putString(KEY_CHATS_INDEX, indexObj.toString())
            .apply()
    }

    @Synchronized
    fun getMessages(context: Context, address: String): List<ChatMessage> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("msgs_$address", "[]") ?: "[]")
        val list = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ts = o.optLong("timestamp", System.currentTimeMillis())
            list.add(
                ChatMessage(
                    id = o.optString("id", "${i}_$ts"),
                    isMine = o.optBoolean("isMine", false),
                    text = o.optString("text", ""),
                    thumbPath = o.optString("thumbPath", "").ifEmpty { null },
                    fullUri = o.optString("fullUri", "").ifEmpty { null },
                    isImage = o.optBoolean("isImage", false),
                    timestamp = ts,
                    status = o.optString("status", "sent")
                )
            )
        }
        return list
    }

    @Synchronized
    fun getPendingMessages(context: Context, address: String): List<ChatMessage> {
        return getMessages(context, address).filter { it.isMine && it.status == "pending" }
    }

    @Synchronized
    fun getAddressesWithPending(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val result = mutableListOf<String>()
        val keys = indexObj.keys()
        while (keys.hasNext()) {
            val addr = keys.next()
            if (addr != "MESH_ALL" && getPendingMessages(context, addr).isNotEmpty()) {
                result.add(addr)
            }
        }
        return result
    }

    @Synchronized
    fun markMessageStatus(context: Context, address: String, messageId: String, newStatus: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val msgKey = "msgs_$address"
        val arr = JSONArray(prefs.getString(msgKey, "[]") ?: "[]")
        var lastText = ""
        var changed = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") == messageId) {
                o.put("status", newStatus)
                changed = true
            }
            if (i == arr.length() - 1) lastText = o.optString("text", "")
        }
        if (!changed) return
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address)
        if (existing != null && lastText.isNotBlank()) {
            existing.put("lastMessage", lastText)
            indexObj.put(address, existing)
        }
        prefs.edit()
            .putString(msgKey, arr.toString())
            .putString(KEY_CHATS_INDEX, indexObj.toString())
            .apply()
    }

    @Synchronized
    fun markMessageStatusByIdGlobal(context: Context, messageId: String, newStatus: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val keys = indexObj.keys()
        while (keys.hasNext()) {
            markMessageStatus(context, keys.next(), messageId, newStatus)
        }
    }

    @Synchronized
    fun saveRelayText(
        context: Context, packetId: String, originAddr: String, originName: String,
        destAddr: String, destName: String, ttl: Int, text: String
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RELAY_BOX, "[]") ?: "[]")
        arr.put(JSONObject().apply {
            put("type", "text")
            put("packetId", packetId)
            put("originAddr", originAddr)
            put("originName", originName)
            put("destAddr", destAddr)
            put("destName", destName)
            put("ttl", ttl)
            put("text", text)
        })
        prefs.edit().putString(KEY_RELAY_BOX, arr.toString()).apply()
    }

    @Synchronized
    fun saveRelayFile(
        context: Context, packetId: String, originAddr: String, originName: String,
        destAddr: String, destName: String, ttl: Int, fileName: String, cachedPath: String
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RELAY_BOX, "[]") ?: "[]")
        arr.put(JSONObject().apply {
            put("type", "file")
            put("packetId", packetId)
            put("originAddr", originAddr)
            put("originName", originName)
            put("destAddr", destAddr)
            put("destName", destName)
            put("ttl", ttl)
            put("fileName", fileName)
            put("cachedPath", cachedPath)
        })
        prefs.edit().putString(KEY_RELAY_BOX, arr.toString()).apply()
    }

    @Synchronized
    fun getRelayItemsFor(context: Context, destAddr: String): List<JSONObject> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RELAY_BOX, "[]") ?: "[]")
        val list = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("destAddr") == destAddr) list.add(o)
        }
        return list
    }

    @Synchronized
    fun removeRelayItem(context: Context, packetId: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RELAY_BOX, "[]") ?: "[]")
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("packetId") != packetId) next.put(o)
        }
        prefs.edit().putString(KEY_RELAY_BOX, next.toString()).apply()
    }

    @Synchronized
    fun getAllChats(context: Context): List<ChatThreadSummary> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val list = mutableListOf<ChatThreadSummary>()
        val keys = indexObj.keys()
        while (keys.hasNext()) {
            val addr = keys.next()
            if (addr == "MESH_ALL") continue
            val o = indexObj.getJSONObject(addr)
            list.add(
                ChatThreadSummary(
                    address = addr,
                    name = o.optString("name", addr),
                    lastMessage = o.optString("lastMessage", ""),
                    lastTimestamp = o.optLong("lastTimestamp", 0L),
                    unreadCount = o.optInt("unreadCount", 0),
                    hops = o.optInt("hops", 1)
                )
            )
        }
        return list.sortedByDescending { it.lastTimestamp }
    }

    @Synchronized
    fun markAsRead(context: Context, address: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address) ?: return
        existing.put("unreadCount", 0)
        indexObj.put(address, existing)
        prefs.edit().putString(KEY_CHATS_INDEX, indexObj.toString()).apply()
    }

    fun formatTime(timestamp: Long): String {
        if (timestamp <= 0L) return ""
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
    }
}
