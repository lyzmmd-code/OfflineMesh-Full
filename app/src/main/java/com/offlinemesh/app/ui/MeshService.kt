package com.offlinemesh.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.*
import java.net.URLConnection
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MeshService : Service() {

    companion object {
        const val ACTION_START = "com.offlinemesh.ACTION_START"
        const val ACTION_STOP = "com.offlinemesh.ACTION_STOP"
        const val ACTION_CONNECT = "com.offlinemesh.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.offlinemesh.ACTION_DISCONNECT"
        const val ACTION_QUEUE_TEXT = "com.offlinemesh.ACTION_QUEUE_TEXT"
        const val ACTION_QUEUE_FILE = "com.offlinemesh.ACTION_QUEUE_FILE"

        const val ACTION_CALL_START = "com.offlinemesh.ACTION_CALL_START"
        const val ACTION_CALL_ACCEPT = "com.offlinemesh.ACTION_CALL_ACCEPT"
        const val ACTION_CALL_END = "com.offlinemesh.ACTION_CALL_END"
        const val ACTION_CALL_TOGGLE_MUTE = "com.offlinemesh.ACTION_CALL_TOGGLE_MUTE"
        const val ACTION_CALL_TOGGLE_SPEAKER = "com.offlinemesh.ACTION_CALL_TOGGLE_SPEAKER"

        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_URI = "extra_uri"

        const val CALL_IDLE = 0
        const val CALL_OUTGOING = 1
        const val CALL_INCOMING = 2
        const val CALL_ACTIVE = 3

        private const val PKT_HELLO = 0
        private const val PKT_TEXT = 1
        private const val PKT_FILE = 2
        private const val PKT_ACK = 3
        private const val PKT_PEERS = 4
        private const val PKT_CALL_INVITE = 5
        private const val PKT_CALL_ACCEPT = 6
        private const val PKT_CALL_END = 7
        private const val PKT_AUDIO = 8
        private const val DEFAULT_TTL = 5

        private const val CHANNEL_BG = "mesh_bg_service"
        private const val CHANNEL_MSG = "mesh_new_messages"
        private const val CHANNEL_CALL = "mesh_voice_calls"
        private const val BG_NOTIF_ID = 1001
        private const val WAKE_NOTIF_ID = 1002
        private const val CALL_NOTIF_ID = 1003

        var isRunning = false
        val connectedPeers = ConcurrentHashMap<String, String>()
        var relayedMessagesCount = 0
        var statusText: String = "جاهز لاستقبال وتمرير الرسائل"
        var activeChatAddress: String? = null
        var onStateChanged: (() -> Unit)? = null

        var callState: Int = CALL_IDLE
        var callPeerAddress: String = ""
        var callPeerName: String = ""
        var callStartTime: Long = 0L
        var isMuted: Boolean = false
        var isSpeakerOn: Boolean = false
        var onCallStateChanged: (() -> Unit)? = null

        fun isPeerConnected(address: String): Boolean {
            return connectedPeers.containsKey(address)
        }

        fun startServiceSafely(context: Context) {
            try {
                val i = Intent(context, MeshService::class.java).apply { action = ACTION_START }
                ContextCompat.startForegroundService(context, i)
            } catch (_: Exception) {
                showWakeupNotification(context)
            }
        }

        fun stopServiceSafely(context: Context) {
            try {
                context.stopService(Intent(context, MeshService::class.java))
            } catch (_: Exception) { }
        }

        private fun showWakeupNotification(context: Context) {
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_MSG, "الرسائل والصور الواردة", NotificationManager.IMPORTANCE_HIGH)
                    )
                }
                val pi = PendingIntent.getActivity(
                    context, 99,
                    Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val n = NotificationCompat.Builder(context, CHANNEL_MSG)
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle("البلوتوث مفعل")
                    .setContentText("اضغط لتفعيل شبكة OfflineMesh في الخلفية")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build()
                nm.notify(WAKE_NOTIF_ID, n)
            } catch (_: Exception) { }
        }
    }

    private val appUuid: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var acceptThread: AcceptThread? = null
    private val connectingSet = ConcurrentHashMap.newKeySet<String>()
    private val connections = ConcurrentHashMap<String, ConnectedThread>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var micThread: Thread? = null
    private var ringtone: Ringtone? = null

    private val retryRunnable = object : Runnable {
        override fun run() {
            if (isRunning && bluetoothAdapter?.isEnabled == true) {
                if (connections.isNotEmpty()) {
                    ChatStore.getAddressesWithPending(this@MeshService).forEach { triggerDelivery(it) }
                } else {
                    val pendingAddrs = ChatStore.getAddressesWithPending(this@MeshService)
                    if (pendingAddrs.isNotEmpty()) {
                        connectToAddress(pendingAddrs.first(), silent = true)
                    }
                }
            }
            mainHandler.postDelayed(this, 8000L)
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF) {
                    endCallInternal(sendSignal = false, logMissed = false)
                    disconnectAll()
                    stopSelf()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannels()
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = btManager?.adapter
        ContextCompat.registerReceiver(
            this, btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED
        )
        mainHandler.postDelayed(retryRunnable, 3000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground("شبكة Mesh نشطة (${connections.size} هواتف متصلة)")
        if (bluetoothAdapter?.isEnabled != true) {
            if (intent?.action == ACTION_QUEUE_TEXT || intent?.action == ACTION_QUEUE_FILE) {
                handleOfflineQueueIntent(intent)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        startServerIfNeeded()

        when (intent?.action) {
            ACTION_CONNECT -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS)
                if (!addr.isNullOrBlank()) connectToAddress(addr, silent = false)
            }
            ACTION_DISCONNECT -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS)
                if (addr == callPeerAddress) endCallInternal(sendSignal = true, logMissed = false)
                if (addr.isNullOrBlank()) disconnectAll()
                else {
                    connections.remove(addr)?.cancel()
                    connectedPeers.remove(addr)
                }
                updateStatus("تم قطع الاتصال")
            }
            ACTION_QUEUE_TEXT -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS) ?: return START_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: addr
                val txt = intent.getStringExtra(EXTRA_TEXT) ?: return START_STICKY
                val msg = ChatMessage(isMine = true, text = txt, thumbPath = null, fullUri = null, isImage = false, timestamp = System.currentTimeMillis(), status = "pending")
                ChatStore.addMessage(this, addr, name, msg, markUnread = false)
                notifyUi()
                triggerDelivery(addr)
            }
            ACTION_QUEUE_FILE -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS) ?: return START_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: addr
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_STICKY
                Thread {
                    queueFileLocally(addr, name, Uri.parse(uriStr))
                    triggerDelivery(addr)
                }.start()
            }
            ACTION_CALL_START -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS) ?: return START_STICKY
                val name = intent.getStringExtra(EXTRA_NAME) ?: addr
                startOutgoingCall(addr, name)
            }
            ACTION_CALL_ACCEPT -> acceptIncomingCall()
            ACTION_CALL_END -> endCallInternal(sendSignal = true, logMissed = callState == CALL_INCOMING)
            ACTION_CALL_TOGGLE_MUTE -> {
                isMuted = !isMuted
                notifyCallUi()
            }
            ACTION_CALL_TOGGLE_SPEAKER -> {
                isSpeakerOn = !isSpeakerOn
                applyAudioRouting()
                notifyCallUi()
            }
            ACTION_STOP -> {
                endCallInternal(sendSignal = false, logMissed = false)
                disconnectAll()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startOutgoingCall(addr: String, name: String) {
        val thread = connections[addr] ?: return
        if (callState != CALL_IDLE) return
        callState = CALL_OUTGOING
        callPeerAddress = addr
        callPeerName = name
        callStartTime = 0L
        isMuted = false
        isSpeakerOn = false
        Thread { thread.sendCallControl(PKT_CALL_INVITE) }.start()
        notifyCallUi()
    }

    private fun acceptIncomingCall() {
        if (callState != CALL_INCOMING) return
        stopRingtone()
        val thread = connections[callPeerAddress]
        if (thread == null) {
            endCallInternal(sendSignal = false, logMissed = false)
            return
        }
        callState = CALL_ACTIVE
        callStartTime = System.currentTimeMillis()
        Thread { thread.sendCallControl(PKT_CALL_ACCEPT) }.start()
        startVoiceEngine()
        notifyCallUi()
    }

    private fun endCallInternal(sendSignal: Boolean, logMissed: Boolean) {
        stopRingtone()
        getSystemService(NotificationManager::class.java).cancel(CALL_NOTIF_ID)
        val prevState = callState
        val peerAddr = callPeerAddress
        val peerName = callPeerName
        val startedAt = callStartTime

        if (sendSignal && peerAddr.isNotBlank()) {
            val thread = connections[peerAddr]
            if (thread != null) {
                Thread { thread.sendCallControl(PKT_CALL_END) }.start()
            }
        }

        stopVoiceEngine()
        callState = CALL_IDLE
        callPeerAddress = ""
        callPeerName = ""
        callStartTime = 0L
        isMuted = false
        isSpeakerOn = false
        notifyCallUi()

        if (peerAddr.isNotBlank()) {
            val summary = when {
                prevState == CALL_ACTIVE && startedAt > 0L -> {
                    val sec = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(1L)
                    String.format("📞 مكالمة صوتية (%02d:%02d)", sec / 60L, sec % 60L)
                }
                logMissed -> "📞 مكالمة صوتية فائتة"
                else -> "📞 مكالمة صوتية منتهية"
            }
            ChatStore.addMessage(
                this, peerAddr, peerName,
                ChatMessage(isMine = prevState == CALL_OUTGOING, text = summary, thumbPath = null, fullUri = null, isImage = false, timestamp = System.currentTimeMillis(), status = "sent"),
                markUnread = logMissed
            )
            notifyUi()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startVoiceEngine() {
        stopVoiceEngine()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return

        val sampleRate = 8000
        val minRecBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val minPlayBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recBufSize = maxOf(minRecBuf, 2048)
        val playBufSize = maxOf(minPlayBuf, 2048)

        try {
            applyAudioRouting()
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recBufSize
            )
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }

            val player = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(playBufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            audioRecord = recorder
            audioTrack = player
            recorder.startRecording()
            player.play()

            micThread = Thread {
                val frame = ByteArray(640)
                while (callState == CALL_ACTIVE && !Thread.currentThread().isInterrupted) {
                    val read = recorder.read(frame, 0, frame.size)
                    if (read > 0 && !isMuted) {
                        val thread = connections[callPeerAddress] ?: break
                        if (!thread.sendAudioFrame(frame, read)) break
                    }
                }
            }.also { it.start() }
        } catch (_: Exception) {
            stopVoiceEngine()
        }
    }

    private fun stopVoiceEngine() {
        try { micThread?.interrupt() } catch (_: Exception) { }
        micThread = null
        try { echoCanceler?.release() } catch (_: Exception) { }
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) { }
        noiseSuppressor = null
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) { }
        audioRecord = null
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) { }
        audioTrack = null
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) { }
    }

    @Suppress("DEPRECATION")
    private fun applyAudioRouting() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.isSpeakerphoneOn = isSpeakerOn
        } catch (_: Exception) { }
    }
    private fun handleOfflineQueueIntent(intent: Intent) {
        val addr = intent.getStringExtra(EXTRA_ADDRESS) ?: return
        val name = intent.getStringExtra(EXTRA_NAME) ?: addr
        if (intent.action == ACTION_QUEUE_TEXT) {
            val txt = intent.getStringExtra(EXTRA_TEXT) ?: return
            val msg = ChatMessage(isMine = true, text = txt, thumbPath = null, fullUri = null, isImage = false, timestamp = System.currentTimeMillis(), status = "pending")
            ChatStore.addMessage(this, addr, name, msg, markUnread = false)
            notifyUi()
        } else if (intent.action == ACTION_QUEUE_FILE) {
            val uriStr = intent.getStringExtra(EXTRA_URI) ?: return
            Thread { queueFileLocally(addr, name, Uri.parse(uriStr)) }.start()
        }
    }

    private fun queueFileLocally(addr: String, peerName: String, uri: Uri) {
        try {
            val fileName = getFileName(uri)
            val mime = contentResolver.getType(uri) ?: ""
            val isImg = isImageName(fileName) || mime.startsWith("image/")
            val outboxDir = File(filesDir, "outbox").apply { mkdirs() }
            val cachedFile = File(outboxDir, "${System.currentTimeMillis()}_$fileName")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(cachedFile).use { output -> input.copyTo(output) }
            } ?: return

            val thumbPath = if (isImg) saveCachedThumbFromFile(cachedFile) else null
            val label = if (isImg) "📷 صورة: $fileName" else "📎 ملف: $fileName"
            val msg = ChatMessage(
                isMine = true, text = label, thumbPath = thumbPath,
                fullUri = cachedFile.absolutePath, isImage = isImg,
                timestamp = System.currentTimeMillis(), status = "pending"
            )
            ChatStore.addMessage(this, addr, peerName, msg, markUnread = false)
            notifyUi()
        } catch (_: Exception) { }
    }

    private fun triggerDelivery(destAddr: String) {
        if (connections.isEmpty()) {
            connectToAddress(destAddr, silent = true)
            return
        }
        Thread {
            val pending = ChatStore.getPendingMessages(this, destAddr)
            val myAddr = ChatStore.getMyAddress(this)
            val myName = getMyDeviceName()
            val destName = ChatStore.getAllChats(this).find { it.address == destAddr }?.name ?: destAddr

            for (m in pending) {
                ChatStore.hasSeenPacket(this, m.id)
                val sentAny = if (m.fullUri != null) {
                    val f = File(m.fullUri)
                    if (!f.exists()) {
                        ChatStore.markMessageStatus(this, destAddr, m.id, "sent")
                        continue
                    }
                    val cleanName = f.name.substringAfter("_", f.name)
                    val bytes = f.readBytes()
                    routeFilePacket(m.id, myAddr, myName, destAddr, destName, DEFAULT_TTL, cleanName, bytes, excludeAddr = null)
                } else {
                    routeTextPacket(m.id, myAddr, myName, destAddr, destName, DEFAULT_TTL, m.text, excludeAddr = null)
                }
                if (sentAny) {
                    ChatStore.markMessageStatus(this, destAddr, m.id, "sent")
                    notifyUi()
                }
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun getMyDeviceName(): String {
        return try {
            if (hasBtPermission()) bluetoothAdapter?.name ?: Build.MODEL else Build.MODEL
        } catch (_: Exception) { Build.MODEL }
    }

    private fun startInForeground(contentText: String) {
        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_BG)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("OfflineMesh يعمل في الخلفية")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(BG_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(BG_NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_BG, "عمل التطبيق في الخلفية", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_MSG, "الرسائل والصور الواردة", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
            nm.createNotificationChannel(NotificationChannel(CHANNEL_CALL, "المكالمات الصوتية الواردة", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        }
    }

    private fun hasBtPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    private fun startServerIfNeeded() {
        if (hasBtPermission() && acceptThread == null) {
            acceptThread = AcceptThread().also { it.start() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToAddress(address: String, silent: Boolean) {
        if (!hasBtPermission() || bluetoothAdapter?.isEnabled != true) return
        if (connections.containsKey(address) || connectingSet.contains(address)) return
        val device = try { bluetoothAdapter?.getRemoteDevice(address) } catch (_: Exception) { null } ?: return
        bluetoothAdapter?.cancelDiscovery()
        val label = device.name ?: address
        ChatStore.ensureContact(this, address, label, 1)
        if (!silent) updateStatus("جارٍ الاتصال بـ $label...")
        connectingSet.add(address)
        ConnectThread(device, silent).start()
    }

    @SuppressLint("MissingPermission")
    private fun manageSocket(s: BluetoothSocket) {
        val addr = s.remoteDevice?.address ?: return
        val name = s.remoteDevice?.name ?: addr
        connectingSet.remove(addr)
        connections.remove(addr)?.cancel()

        connectedPeers[addr] = name
        ChatStore.ensureContact(this, addr, name, 1)

        val ct = ConnectedThread(s, addr, name)
        connections[addr] = ct
        ct.start()

        startInForeground("شبكة Mesh نشطة (${connections.size} هواتف متصلة)")
        updateStatus("متصل مع $name")

        Thread {
            ct.sendHello(addr, getMyDeviceName())
            broadcastKnownPeers()
            flushStoredRelaysFor(addr)
            ChatStore.getAddressesWithPending(this).forEach { triggerDelivery(it) }
        }.start()
    }

    private fun disconnectAll() {
        connectingSet.clear()
        connections.values.forEach { it.cancel() }
        connections.clear()
        connectedPeers.clear()
        if (isRunning) startInForeground("جاهز لاستقبال وتمرير الرسائل")
    }

    private fun updateStatus(msg: String) {
        statusText = msg
        notifyUi()
    }

    private fun notifyUi() {
        mainHandler.post { onStateChanged?.invoke() }
    }

    private fun notifyCallUi() {
        mainHandler.post { onCallStateChanged?.invoke() }
    }

    private fun routeTextPacket(
        packetId: String, originAddr: String, originName: String,
        destAddr: String, destName: String, ttl: Int, text: String, excludeAddr: String?
    ): Boolean {
        if (ttl <= 0 || connections.isEmpty()) return false
        val directTarget = connections[destAddr]
        if (directTarget != null && destAddr != excludeAddr) {
            return directTarget.sendMeshText(packetId, originAddr, originName, destAddr, destName, ttl, text)
        }
        var sent = false
        for ((peerAddr, thread) in connections) {
            if (peerAddr == excludeAddr) continue
            if (thread.sendMeshText(packetId, originAddr, originName, destAddr, destName, ttl, text)) sent = true
        }
        return sent
    }

    private fun routeFilePacket(
        packetId: String, originAddr: String, originName: String,
        destAddr: String, destName: String, ttl: Int, fileName: String, bytes: ByteArray, excludeAddr: String?
    ): Boolean {
        if (ttl <= 0 || connections.isEmpty()) return false
        val directTarget = connections[destAddr]
        if (directTarget != null && destAddr != excludeAddr) {
            return directTarget.sendMeshFile(packetId, originAddr, originName, destAddr, destName, ttl, fileName, bytes)
        }
        var sent = false
        for ((peerAddr, thread) in connections) {
            if (peerAddr == excludeAddr) continue
            if (thread.sendMeshFile(packetId, originAddr, originName, destAddr, destName, ttl, fileName, bytes)) sent = true
        }
        return sent
    }

    private fun routeAckPacket(
        ackId: String, originalMsgId: String, originAddr: String, destAddr: String, ttl: Int, excludeAddr: String?
    ) {
        if (ttl <= 0 || connections.isEmpty()) return
        val directTarget = connections[destAddr]
        if (directTarget != null && destAddr != excludeAddr) {
            directTarget.sendMeshAck(ackId, originalMsgId, originAddr, destAddr, ttl)
            return
        }
        for ((peerAddr, thread) in connections) {
            if (peerAddr == excludeAddr) continue
            thread.sendMeshAck(ackId, originalMsgId, originAddr, destAddr, ttl)
        }
    }

    private fun broadcastKnownPeers() {
        val known = ChatStore.getAllChats(this).map { Triple(it.address, it.name, it.hops) }
        if (known.isEmpty()) return
        for ((_, thread) in connections) thread.sendPeerList(DEFAULT_TTL, known)
    }

    private fun flushStoredRelaysFor(targetAddr: String) {
        val thread = connections[targetAddr] ?: return
        val items = ChatStore.getRelayItemsFor(this, targetAddr)
        for (o in items) {
            val pid = o.optString("packetId")
            val ok = if (o.optString("type") == "file") {
                val f = File(o.optString("cachedPath"))
                if (f.exists()) {
                    val sent = thread.sendMeshFile(
                        pid, o.optString("originAddr"), o.optString("originName"),
                        targetAddr, o.optString("destName"), o.optInt("ttl", 2),
                        o.optString("fileName"), f.readBytes()
                    )
                    if (sent) f.delete()
                    sent
                } else true
            } else {
                thread.sendMeshText(
                    pid, o.optString("originAddr"), o.optString("originName"),
                    targetAddr, o.optString("destName"), o.optInt("ttl", 2),
                    o.optString("text")
                )
            }
            if (ok) ChatStore.removeRelayItem(this, pid)
        }
    }

    private fun showIncomingCallNotification(callerName: String) {
        val callIntent = Intent(this, CallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        try { startActivity(callIntent) } catch (_: Exception) { }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val pi = PendingIntent.getActivity(this, 88, callIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_CALL)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("مكالمة صوتية واردة")
            .setContentText("يتصل بك $callerName عبر OfflineMesh")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(CALL_NOTIF_ID, notif)
    }

    private fun showMessageNotification(chatAddr: String, title: String, body: String) {
        if (activeChatAddress == chatAddr) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val chatIntent = Intent(this, ChatActivity::class.java).apply {
            putExtra(EXTRA_ADDRESS, chatAddr)
            putExtra(EXTRA_NAME, title)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(this, chatAddr.hashCode(), chatIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_MSG)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(chatAddr.hashCode(), notif)
    }

    @SuppressLint("MissingPermission")
    private inner class AcceptThread : Thread() {
        private val srv: BluetoothServerSocket? = try {
            bluetoothAdapter?.listenUsingRfcommWithServiceRecord("OfflineMesh", appUuid)
        } catch (_: IOException) { null }

        override fun run() {
            while (!isInterrupted) {
                val s = try { srv?.accept() } catch (_: IOException) { break }
                if (s != null) manageSocket(s)
            }
            acceptThread = null
        }
        fun cancel() { try { srv?.close() } catch (_: IOException) {} }
    }

    @SuppressLint("MissingPermission")
    private inner class ConnectThread(private val d: BluetoothDevice, private val silent: Boolean) : Thread() {
        private val sock: BluetoothSocket? = try { d.createRfcommSocketToServiceRecord(appUuid) } catch (_: IOException) { null }
        override fun run() {
            val s = sock ?: run { connectingSet.remove(d.address); return }
            try {
                s.connect()
                manageSocket(s)
            } catch (_: IOException) {
                connectingSet.remove(d.address)
                if (!silent) updateStatus("تعذر الاتصال المباشر — سيتم التمرير عبر الشبكة")
                try { s.close() } catch (_: IOException) {}
            }
        }
        fun cancel() { try { sock?.close() } catch (_: IOException) {} }
    }

    private inner class ConnectedThread(
        private val sock: BluetoothSocket,
        private val peerAddress: String,
        private var peerName: String
    ) : Thread() {
        private val inS = DataInputStream(BufferedInputStream(sock.inputStream))
        private val outS = DataOutputStream(BufferedOutputStream(sock.outputStream))

        override fun run() {
            while (!isInterrupted) {
                try {
                    when (inS.readInt()) {
                        PKT_HELLO -> {
                            val myObserved = inS.readUTF()
                            val remoteName = inS.readUTF()
                            ChatStore.saveMyAddress(this@MeshService, myObserved)
                            if (remoteName.isNotBlank()) {
                                peerName = remoteName
                                connectedPeers[peerAddress] = remoteName
                                ChatStore.ensureContact(this@MeshService, peerAddress, remoteName, 1)
                            }
                            notifyUi()
                        }
                        PKT_TEXT -> handleIncomingText()
                        PKT_FILE -> handleIncomingFile()
                        PKT_ACK -> handleIncomingAck()
                        PKT_PEERS -> handleIncomingPeers()
                        PKT_CALL_INVITE -> {
                            if (callState != CALL_IDLE) {
                                sendCallControl(PKT_CALL_END)
                            } else {
                                callState = CALL_INCOMING
                                callPeerAddress = peerAddress
                                callPeerName = peerName
                                callStartTime = 0L
                                isMuted = false
                                isSpeakerOn = false
                                startRingtone()
                                showIncomingCallNotification(peerName)
                                notifyCallUi()
                            }
                        }
                        PKT_CALL_ACCEPT -> {
                            if (callState == CALL_OUTGOING && callPeerAddress == peerAddress) {
                                callState = CALL_ACTIVE
                                callStartTime = System.currentTimeMillis()
                                startVoiceEngine()
                                notifyCallUi()
                            }
                        }
                        PKT_CALL_END -> {
                            if (callPeerAddress == peerAddress) {
                                endCallInternal(sendSignal = false, logMissed = callState == CALL_INCOMING)
                            }
                        }
                        PKT_AUDIO -> {
                            val len = inS.readInt()
                            val buf = ByteArray(len)
                            inS.readFully(buf)
                            if (callState == CALL_ACTIVE && callPeerAddress == peerAddress) {
                                try { audioTrack?.write(buf, 0, len) } catch (_: Exception) { }
                            }
                        }
                    }
                } catch (_: IOException) {
                    if (callPeerAddress == peerAddress) {
                        endCallInternal(sendSignal = false, logMissed = false)
                    }
                    connections.remove(peerAddress)
                    connectedPeers.remove(peerAddress)
                    startInForeground("شبكة Mesh نشطة (${connections.size} هواتف متصلة)")
                    updateStatus("انفصل $peerName (المتبقي: ${connections.size})")
                    break
                }
            }
        }

        private fun handleIncomingText() {
            val packetId = inS.readUTF()
            val originAddr = inS.readUTF()
            val originName = inS.readUTF()
            val destAddr = inS.readUTF()
            val destName = inS.readUTF()
            val ttl = inS.readInt()
            val txt = inS.readUTF()

            if (ChatStore.hasSeenPacket(this@MeshService, packetId)) return

            val myAddr = ChatStore.getMyAddress(this@MeshService)
            val isForMe = destAddr == myAddr

            if (isForMe) {
                ChatStore.ensureContact(this@MeshService, originAddr, originName, if (originAddr == peerAddress) 1 else 2)
                val unread = activeChatAddress != originAddr
                ChatStore.addMessage(
                    this@MeshService, originAddr, originName,
                    ChatMessage(id = packetId, isMine = false, text = txt, thumbPath = null, fullUri = null, isImage = false, timestamp = System.currentTimeMillis(), status = "sent"),
                    markUnread = unread
                )
                showMessageNotification(originAddr, originName, txt)
                routeAckPacket(UUID.randomUUID().toString(), packetId, myAddr, originAddr, DEFAULT_TTL, excludeAddr = null)
                notifyUi()
            } else if (ttl > 1) {
                val forwarded = routeTextPacket(packetId, originAddr, originName, destAddr, destName, ttl - 1, txt, excludeAddr = peerAddress)
                relayedMessagesCount++
                if (!forwarded) {
                    ChatStore.saveRelayText(this@MeshService, packetId, originAddr, originName, destAddr, destName, ttl - 1, txt)
                }
                updateStatus("تم تمرير رسالة من $originName إلى $destName")
            }
        }

        private fun handleIncomingFile() {
            val packetId = inS.readUTF()
            val originAddr = inS.readUTF()
            val originName = inS.readUTF()
            val destAddr = inS.readUTF()
            val destName = inS.readUTF()
            val ttl = inS.readInt()
            val fileName = inS.readUTF()
            val size = inS.readLong()

            val bytes = ByteArray(size.toInt())
            inS.readFully(bytes)

            if (ChatStore.hasSeenPacket(this@MeshService, packetId)) return

            val myAddr = ChatStore.getMyAddress(this@MeshService)
            val isForMe = destAddr == myAddr

            if (isForMe) {
                saveReceivedFileLocally(packetId, originAddr, originName, fileName, bytes)
                routeAckPacket(UUID.randomUUID().toString(), packetId, myAddr, originAddr, DEFAULT_TTL, excludeAddr = null)
            } else if (ttl > 1) {
                val forwarded = routeFilePacket(packetId, originAddr, originName, destAddr, destName, ttl - 1, fileName, bytes, excludeAddr = peerAddress)
                relayedMessagesCount++
                if (!forwarded) {
                    val relayDir = File(filesDir, "relay_cache").apply { mkdirs() }
                    val rf = File(relayDir, "${packetId}_$fileName")
                    FileOutputStream(rf).use { it.write(bytes) }
                    ChatStore.saveRelayFile(this@MeshService, packetId, originAddr, originName, destAddr, destName, ttl - 1, fileName, rf.absolutePath)
                }
                updateStatus("تم تمرير ملف ($fileName) إلى $destName")
            }
        }

        private fun saveReceivedFileLocally(
            packetId: String, originAddr: String, originName: String,
            name: String, bytes: ByteArray
        ) {
            try {
                val mime = URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
                val isImg = isImageName(name) || mime.startsWith("image/")
                var savedUri: Uri? = null
                var savedFile: File? = null

                val out = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OfflineMesh")
                    }
                    savedUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                    savedUri?.let { contentResolver.openOutputStream(it) }
                } else {
                    val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OfflineMesh").apply { mkdirs() }
                    savedFile = File(dir, name)
                    FileOutputStream(savedFile)
                }
                out?.use { it.write(bytes); it.flush() }

                val finalUri = savedUri ?: savedFile?.let { Uri.fromFile(it) }
                val thumbPath = if (isImg) saveCachedThumbFromBytes(bytes) else null
                val label = if (isImg) "📷 صورة: $name" else "📎 ملف: $name"
                val unread = activeChatAddress != originAddr

                ChatStore.ensureContact(this@MeshService, originAddr, originName, if (originAddr == peerAddress) 1 else 2)
                ChatStore.addMessage(
                    this@MeshService, originAddr, originName,
                    ChatMessage(id = packetId, isMine = false, text = label, thumbPath = thumbPath, fullUri = finalUri?.toString(), isImage = isImg, timestamp = System.currentTimeMillis(), status = "sent"),
                    markUnread = unread
                )
                showMessageNotification(originAddr, originName, label)
                notifyUi()
            } catch (_: Exception) { }
        }

        private fun handleIncomingAck() {
            val ackId = inS.readUTF()
            val originalMsgId = inS.readUTF()
            val originAddr = inS.readUTF()
            val destAddr = inS.readUTF()
            val ttl = inS.readInt()

            if (ChatStore.hasSeenPacket(this@MeshService, ackId)) return
            val myAddr = ChatStore.getMyAddress(this@MeshService)
            if (destAddr == myAddr) {
                ChatStore.markMessageStatusByIdGlobal(this@MeshService, originalMsgId, "delivered")
                notifyUi()
            } else if (ttl > 1) {
                routeAckPacket(ackId, originalMsgId, originAddr, destAddr, ttl - 1, excludeAddr = peerAddress)
            }
        }

        private fun handleIncomingPeers() {
            val ttl = inS.readInt()
            val count = inS.readInt()
            val myAddr = ChatStore.getMyAddress(this@MeshService)
            val forwardList = mutableListOf<Triple<String, String, Int>>()
            for (i in 0 until count) {
                val pAddr = inS.readUTF()
                val pName = inS.readUTF()
                val pHops = inS.readInt()
                if (pAddr != myAddr && pAddr != "MESH_ALL" && !connections.containsKey(pAddr)) {
                    ChatStore.ensureContact(this@MeshService, pAddr, pName, pHops + 1)
                    forwardList.add(Triple(pAddr, pName, pHops + 1))
                }
            }
            notifyUi()
            if (ttl > 1 && forwardList.isNotEmpty()) {
                for ((otherAddr, thread) in connections) {
                    if (otherAddr != peerAddress) thread.sendPeerList(ttl - 1, forwardList)
                }
            }
        }

        fun sendCallControl(pktType: Int) {
            try {
                synchronized(outS) { outS.writeInt(pktType); outS.flush() }
            } catch (_: IOException) { }
        }

        fun sendAudioFrame(buf: ByteArray, len: Int): Boolean {
            return try {
                synchronized(outS) {
                    outS.writeInt(PKT_AUDIO); outS.writeInt(len); outS.write(buf, 0, len); outS.flush()
                }
                true
            } catch (_: IOException) { false }
        }

        fun sendHello(observedPeerAddr: String, myName: String) {
            try {
                synchronized(outS) {
                    outS.writeInt(PKT_HELLO); outS.writeUTF(observedPeerAddr); outS.writeUTF(myName); outS.flush()
                }
            } catch (_: IOException) { }
        }

        fun sendMeshText(
            packetId: String, originAddr: String, originName: String,
            destAddr: String, destName: String, ttl: Int, text: String
        ): Boolean {
            return try {
                synchronized(outS) {
                    outS.writeInt(PKT_TEXT); outS.writeUTF(packetId); outS.writeUTF(originAddr); outS.writeUTF(originName)
                    outS.writeUTF(destAddr); outS.writeUTF(destName); outS.writeInt(ttl); outS.writeUTF(text); outS.flush()
                }
                true
            } catch (_: IOException) { false }
        }

        fun sendMeshFile(
            packetId: String, originAddr: String, originName: String,
            destAddr: String, destName: String, ttl: Int, fileName: String, bytes: ByteArray
        ): Boolean {
            return try {
                synchronized(outS) {
                    outS.writeInt(PKT_FILE); outS.writeUTF(packetId); outS.writeUTF(originAddr); outS.writeUTF(originName)
                    outS.writeUTF(destAddr); outS.writeUTF(destName); outS.writeInt(ttl); outS.writeUTF(fileName)
                    outS.writeLong(bytes.size.toLong()); outS.write(bytes); outS.flush()
                }
                true
            } catch (_: IOException) { false }
        }

        fun sendMeshAck(ackId: String, originalMsgId: String, originAddr: String, destAddr: String, ttl: Int) {
            try {
                synchronized(outS) {
                    outS.writeInt(PKT_ACK); outS.writeUTF(ackId); outS.writeUTF(originalMsgId)
                    outS.writeUTF(originAddr); outS.writeUTF(destAddr); outS.writeInt(ttl); outS.flush()
                }
            } catch (_: IOException) { }
        }

        fun sendPeerList(ttl: Int, peers: List<Triple<String, String, Int>>) {
            try {
                synchronized(outS) {
                    outS.writeInt(PKT_PEERS); outS.writeInt(ttl); outS.writeInt(peers.size)
                    for ((a, n, h) in peers) { outS.writeUTF(a); outS.writeUTF(n); outS.writeInt(h) }
                    outS.flush()
                }
            } catch (_: IOException) { }
        }

        fun cancel() { try { sock.close() } catch (_: IOException) {} }
    }

    private fun isImageName(n: String): Boolean {
        val l = n.lowercase()
        return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".gif")
    }

    private fun saveCachedThumbFromBytes(bytes: ByteArray): String? {
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            writeThumbBitmap(bmp)
        } catch (_: Exception) { null }
    }

    private fun saveCachedThumbFromFile(file: File): String? {
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            writeThumbBitmap(bmp)
        } catch (_: Exception) { null }
    }

    private fun writeThumbBitmap(bmp: Bitmap): String {
        val scale = 420f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val f = File(cacheDir, "th_${System.currentTimeMillis()}.jpg")
        FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return f.absolutePath
    }

    private fun getFileName(uri: Uri): String {
        var res = "file_${System.currentTimeMillis()}"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx != -1 && c.moveToFirst()) res = c.getString(idx) ?: res
        }
        return res
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        endCallInternal(sendSignal = false, logMissed = false)
        mainHandler.removeCallbacks(retryRunnable)
        try { unregisterReceiver(btReceiver) } catch (_: Exception) {}
        acceptThread?.cancel(); acceptThread = null
        disconnectAll()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}