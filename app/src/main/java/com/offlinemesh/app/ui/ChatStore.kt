package com.offlinemesh.app.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatMessage(
    val isMine: Boolean,
    val text: String,
    val thumbPath: String?,
    val fullUri: String?,
    val isImage: Boolean,
    val timestamp: Long
)

data class ChatThreadSummary(
    val address: String,
    val name: String,
    val lastMessage: String,
    val lastTimestamp: Long,
    val unreadCount: Int
)

object ChatStore {
    private const val PREFS_NAME = "offlinemesh_chats_db"
    private const val KEY_CHATS_INDEX = "chats_index"

    @Synchronized
    fun ensureContact(context: Context, address: String, name: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address)
        if (existing == null) {
            val item = JSONObject().apply {
                put("name", name)
                put("lastMessage", "ابدأ المحادثة الآن...")
                put("lastTimestamp", System.currentTimeMillis())
                put("unreadCount", 0)
            }
            indexObj.put(address, item)
        } else if (name.isNotBlank() && name != "جهاز" && name != address) {
            existing.put("name", name)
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
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val msgKey = "msgs_$address"
        val arr = JSONArray(prefs.getString(msgKey, "[]") ?: "[]")

        val msgJson = JSONObject().apply {
            put("isMine", msg.isMine)
            put("text", msg.text)
            put("thumbPath", msg.thumbPath ?: "")
            put("fullUri", msg.fullUri ?: "")
            put("isImage", msg.isImage)
            put("timestamp", msg.timestamp)
        }
        arr.put(msgJson)

        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val existing = indexObj.optJSONObject(address)
        val oldName = existing?.optString("name", "") ?: ""
        val finalName = if (name.isNotBlank() && name != "جهاز" && name != address) name
                        else if (oldName.isNotBlank()) oldName else address
        val oldUnread = existing?.optInt("unreadCount", 0) ?: 0
        val newUnread = if (markUnread) oldUnread + 1 else oldUnread

        val summaryJson = JSONObject().apply {
            put("name", finalName)
            put("lastMessage", msg.text)
            put("lastTimestamp", msg.timestamp)
            put("unreadCount", newUnread)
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
            list.add(
                ChatMessage(
                    isMine = o.optBoolean("isMine", false),
                    text = o.optString("text", ""),
                    thumbPath = o.optString("thumbPath", "").ifEmpty { null },
                    fullUri = o.optString("fullUri", "").ifEmpty { null },
                    isImage = o.optBoolean("isImage", false),
                    timestamp = o.optLong("timestamp", System.currentTimeMillis())
                )
            )
        }
        return list
    }

    @Synchronized
    fun getAllChats(context: Context): List<ChatThreadSummary> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val indexObj = JSONObject(prefs.getString(KEY_CHATS_INDEX, "{}") ?: "{}")
        val list = mutableListOf<ChatThreadSummary>()
        val keys = indexObj.keys()
        while (keys.hasNext()) {
            val addr = keys.next()
            val o = indexObj.getJSONObject(addr)
            list.add(
                ChatThreadSummary(
                    address = addr,
                    name = o.optString("name", addr),
                    lastMessage = o.optString("lastMessage", ""),
                    lastTimestamp = o.optLong("lastTimestamp", 0L),
                    unreadCount = o.optInt("unreadCount", 0)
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
