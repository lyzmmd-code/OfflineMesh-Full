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
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.*
import java.net.URLConnection
import java.util.UUID

class MeshService : Service() {

    companion object {
        const val ACTION_START = "com.offlinemesh.ACTION_START"
        const val ACTION_STOP = "com.offlinemesh.ACTION_STOP"
        const val ACTION_CONNECT = "com.offlinemesh.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.offlinemesh.ACTION_DISCONNECT"
        const val ACTION_QUEUE_TEXT = "com.offlinemesh.ACTION_QUEUE_TEXT"
        const val ACTION_QUEUE_FILE = "com.offlinemesh.ACTION_QUEUE_FILE"

        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_URI = "extra_uri"

        private const val CHANNEL_BG = "mesh_bg_service"
        private const val CHANNEL_MSG = "mesh_new_messages"
        private const val BG_NOTIF_ID = 1001
        private const val WAKE_NOTIF_ID = 1002

        var isRunning = false
        var connectedAddress: String? = null
        var connectedName: String? = null
        var statusText: String = "جاهز لاستقبال الرسائل في الخلفية"
        var activeChatAddress: String? = null
        var onStateChanged: (() -> Unit)? = null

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
                    .setContentText("اضغط لتفعيل استقبال رسائل OfflineMesh في الخلفية")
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
    private var connectThread: ConnectThread? = null
    private var connectedThread: ConnectedThread? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val retryRunnable = object : Runnable {
        override fun run() {
            if (isRunning && bluetoothAdapter?.isEnabled == true && connectedThread == null && connectThread == null) {
                val pendingAddrs = ChatStore.getAddressesWithPending(this@MeshService)
                if (pendingAddrs.isNotEmpty()) {
                    connectToAddress(pendingAddrs.first(), silent = true)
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
        startInForeground("جاهز لاستقبال الرسائل في الخلفية")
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
                disconnectAll()
                updateStatus("تم قطع الاتصال (الاستقبال نشط)")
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
            ACTION_STOP -> {
                disconnectAll()
                stopSelf()
            }
        }
        return START_STICKY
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
                isMine = true,
                text = label,
                thumbPath = thumbPath,
                fullUri = cachedFile.absolutePath,
                isImage = isImg,
                timestamp = System.currentTimeMillis(),
                status = "pending"
            )
            ChatStore.addMessage(this, addr, peerName, msg, markUnread = false)
            notifyUi()
        } catch (_: Exception) { }
    }

    private fun triggerDelivery(addr: String) {
        val active = connectedThread
        if (connectedAddress == addr && active != null) {
            Thread { active.flushPendingQueue() }.start()
        } else {
            connectToAddress(addr, silent = true)
        }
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
        val device = try { bluetoothAdapter?.getRemoteDevice(address) } catch (_: Exception) { null } ?: return
        bluetoothAdapter?.cancelDiscovery()
        connectThread?.cancel()
        connectedThread?.cancel()
        val label = device.name ?: address
        ChatStore.ensureContact(this, address, label)
        if (!silent) updateStatus("جارٍ الاتصال بـ $label...")
        connectThread = ConnectThread(device, silent).also { it.start() }
    }

    @SuppressLint("MissingPermission")
    private fun manageSocket(s: BluetoothSocket) {
        connectedThread?.cancel()
        connectThread = null
        val addr = s.remoteDevice?.address ?: "unknown"
        val name = s.remoteDevice?.name ?: addr
        connectedAddress = addr
        connectedName = name
        ChatStore.ensureContact(this, addr, name)
        val ct = ConnectedThread(s, addr, name)
        connectedThread = ct
        ct.start()
        startInForeground("متصل الآن مع: $name")
        updateStatus("متصل بنجاح مع: $name")
        Thread { ct.flushPendingQueue() }.start()
    }

    private fun disconnectAll() {
        connectThread?.cancel(); connectThread = null
        connectedThread?.cancel(); connectedThread = null
        connectedAddress = null
        connectedName = null
        if (isRunning) startInForeground("جاهز لاستقبال الرسائل في الخلفية")
    }

    private fun updateStatus(msg: String) {
        statusText = msg
        notifyUi()
    }

    private fun notifyUi() {
        mainHandler.post { onStateChanged?.invoke() }
    }

    private fun showMessageNotification(senderAddress: String, senderName: String, body: String) {
        if (activeChatAddress == senderAddress) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val chatIntent = Intent(this, ChatActivity::class.java).apply {
            putExtra(EXTRA_ADDRESS, senderAddress)
            putExtra(EXTRA_NAME, senderName)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(this, senderAddress.hashCode(), chatIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_MSG)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(senderName)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(senderAddress.hashCode(), notif)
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
    private inner class ConnectThread(d: BluetoothDevice, private val silent: Boolean) : Thread() {
        private val sock: BluetoothSocket? = try { d.createRfcommSocketToServiceRecord(appUuid) } catch (_: IOException) { null }
        override fun run() {
            val s = sock ?: return
            try {
                s.connect()
                manageSocket(s)
            } catch (_: IOException) {
                connectThread = null
                if (!silent) updateStatus("الطرف الآخر غير متصل — الرسائل محفوظة وستُرسل تلقائياً")
                try { s.close() } catch (_: IOException) {}
            }
        }
        fun cancel() { try { sock?.close() } catch (_: IOException) {} }
    }

    private inner class ConnectedThread(
        private val sock: BluetoothSocket,
        private val peerAddress: String,
        private val peerName: String
    ) : Thread() {
        private val inS = DataInputStream(BufferedInputStream(sock.inputStream))
        private val outS = DataOutputStream(BufferedOutputStream(sock.outputStream))

        override fun run() {
            while (!isInterrupted) {
                try {
                    when (inS.readInt()) {
                        1 -> {
                            val txt = inS.readUTF()
                            val unread = activeChatAddress != peerAddress
                            ChatStore.addMessage(
                                this@MeshService, peerAddress, peerName,
                                ChatMessage(isMine = false, text = txt, thumbPath = null, fullUri = null, isImage = false, timestamp = System.currentTimeMillis(), status = "sent"),
                                markUnread = unread
                            )
                            showMessageNotification(peerAddress, peerName, txt)
                            notifyUi()
                        }
                        2 -> receiveFile(inS.readUTF(), inS.readLong())
                    }
                } catch (_: IOException) {
                    if (connectedAddress == peerAddress) {
                        connectedAddress = null
                        connectedName = null
                        connectedThread = null
                        startInForeground("جاهز لاستقبال الرسائل في الخلفية")
                        updateStatus("بانتظار اتصال $peerName")
                    }
                    break
                }
            }
        }

        @Synchronized
        fun flushPendingQueue() {
            val pending = ChatStore.getPendingMessages(this@MeshService, peerAddress)
            for (m in pending) {
                try {
                    if (m.fullUri != null) {
                        val f = File(m.fullUri)
                        if (!f.exists()) {
                            ChatStore.markMessageSent(this@MeshService, peerAddress, m.id)
                            continue
                        }
                        val cleanName = f.name.substringAfter("_", f.name)
                        val bytes = f.readBytes()
                        synchronized(outS) {
                            outS.writeInt(2); outS.writeUTF(cleanName); outS.writeLong(bytes.size.toLong()); outS.write(bytes); outS.flush()
                        }
                    } else {
                        synchronized(outS) {
                            outS.writeInt(1); outS.writeUTF(m.text); outS.flush()
                        }
                    }
                    ChatStore.markMessageSent(this@MeshService, peerAddress, m.id)
                    notifyUi()
                } catch (_: IOException) {
                    break
                }
            }
        }

        private fun receiveFile(name: String, size: Long) {
            updateStatus("جارٍ استقبال: $name...")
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

                val buf = ByteArray(8192); var rem = size
                out.use { st ->
                    while (rem > 0L) {
                        val r = inS.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (r == -1) break
                        st?.write(buf, 0, r); rem -= r
                    }
                    st?.flush()
                }

                val finalUri = savedUri ?: savedFile?.let { Uri.fromFile(it) }
                val thumbPath = if (isImg && finalUri != null) saveCachedThumbFromUri(finalUri) else null
                val label = if (isImg) "📷 صورة: $name" else "📎 ملف: $name"
                val unread = activeChatAddress != peerAddress

                ChatStore.addMessage(
                    this@MeshService, peerAddress, peerName,
                    ChatMessage(isMine = false, text = label, thumbPath = thumbPath, fullUri = finalUri?.toString(), isImage = isImg, timestamp = System.currentTimeMillis(), status = "sent"),
                    markUnread = unread
                )
                showMessageNotification(peerAddress, peerName, label)
                updateStatus("حُفظ في Download/OfflineMesh")
            } catch (_: Exception) { updateStatus("خطأ في حفظ الملف") }
        }

        private fun saveCachedThumbFromUri(uri: Uri): String? {
            return try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
                writeThumbFile(bmp)
            } catch (_: Exception) { null }
        }

        private fun writeThumbFile(bmp: Bitmap): String {
            val scale = 420f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
            val f = File(cacheDir, "th_${System.currentTimeMillis()}.jpg")
            FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            return f.absolutePath
        }

        private fun isImageName(n: String): Boolean {
            val l = n.lowercase()
            return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".gif")
        }

        fun cancel() { try { sock.close() } catch (_: IOException) {} }
    }

    private fun saveCachedThumbFromFile(file: File): String? {
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            val scale = 420f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
            val f = File(cacheDir, "th_${System.currentTimeMillis()}.jpg")
            FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            f.absolutePath
        } catch (_: Exception) { null }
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
        mainHandler.removeCallbacks(retryRunnable)
        try { unregisterReceiver(btReceiver) } catch (_: Exception) {}
        acceptThread?.cancel(); acceptThread = null
        disconnectAll()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}