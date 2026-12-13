package com.offlinemesh.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.offlinemesh.app.databinding.ActivityMainBinding
import java.io.*
import java.net.URLConnection
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var bluetoothAdapter: BluetoothAdapter? = null
    private val deviceList = mutableListOf<BluetoothDevice>()
    private val deviceNames = mutableListOf<String>()
    private lateinit var listAdapter: ArrayAdapter<String>
    private var acceptThread: AcceptThread? = null
    private var connectThread: ConnectThread? = null
    private var connectedThread: ConnectedThread? = null
    private val appUuid: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")

    private lateinit var chatContainer: LinearLayout
    private var chatScrollView: ScrollView? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res.values.all { it }) ensureBluetoothEnabledAndStart()
        else Toast.makeText(this, "يرجى منح أذونات البلوتوث", Toast.LENGTH_LONG).show()
    }
    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (bluetoothAdapter?.isEnabled == true) startServerAndScan() }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val t = connectedThread
            if (t == null) Toast.makeText(this, "اتصل بهاتف آخر أولاً", Toast.LENGTH_SHORT).show()
            else Thread { t.sendFile(uri) }.start()
        }
    }
    private val discoveryReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothDevice.ACTION_FOUND) {
                @Suppress("DEPRECATION")
                val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (d != null && deviceList.none { it.address == d.address }) {
                    deviceList.add(d)
                    deviceNames.add("${d.name ?: "جهاز"}\n${d.address}")
                    listAdapter.notifyDataSetChanged()
                }
            } else if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) {
                updateStatus("انتهى الفحص. اضغط على أي جهاز للاتصال")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupChatContainer()

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = btManager.adapter
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, deviceNames)
        binding.lvDevices.adapter = listAdapter

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(this, discoveryReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        binding.btnScan.setOnClickListener {
            if (hasPermissions()) ensureBluetoothEnabledAndStart() else requestBtPermissions()
        }
        binding.btnDiscoverable.setOnClickListener {
            if (!hasPermissions()) { requestBtPermissions(); return@setOnClickListener }
            val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            enableBtLauncher.launch(i)
        }
        binding.lvDevices.setOnItemClickListener { _, _, pos, _ ->
            if (pos in deviceList.indices) connectToDevice(deviceList[pos])
        }
        binding.btnSendMsg.setOnClickListener {
            val txt = binding.etMessage.text.toString().trim()
            val t = connectedThread
            if (txt.isEmpty()) return@setOnClickListener
            if (t == null) Toast.makeText(this, "غير متصل بأي جهاز", Toast.LENGTH_SHORT).show()
            else { binding.etMessage.setText(""); Thread { t.sendText(txt) }.start() }
        }
        binding.btnSendFile.setOnClickListener {
            if (connectedThread == null) Toast.makeText(this, "اتصل بهاتف آخر أولاً", Toast.LENGTH_SHORT).show()
            else filePickerLauncher.launch("*/*")
        }
        binding.btnDisconnect.setOnClickListener { disconnectAll(); updateStatus("تم قطع الاتصال") }
        if (hasPermissions() && bluetoothAdapter?.isEnabled == true) startServer()
    }

    private fun setupChatContainer() {
        val oldTv = binding.tvChatLog
        val parent = oldTv.parent as? ViewGroup ?: return
        val index = parent.indexOfChild(oldTv)
        val lp = oldTv.layoutParams

        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (parent is ScrollView) {
            parent.removeView(oldTv)
            oldTv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            chatContainer.addView(oldTv)
            parent.addView(chatContainer, index, lp)
            chatScrollView = parent
        } else {
            val sv = ScrollView(this).apply {
                layoutParams = lp
                background = oldTv.background
                setPadding(oldTv.paddingLeft, oldTv.paddingTop, oldTv.paddingRight, oldTv.paddingBottom)
            }
            oldTv.background = null
            oldTv.setPadding(0, 0, 0, 0)
            parent.removeView(oldTv)
            oldTv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            chatContainer.addView(oldTv)
            sv.addView(chatContainer)
            parent.addView(sv, index)
            chatScrollView = sv
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun scrollToBottom() {
        chatScrollView?.post { chatScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun hasPermissions() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestBtPermissions() = permissionLauncher.launch(requiredPermissions())

    @SuppressLint("MissingPermission")
    private fun ensureBluetoothEnabledAndStart() {
        val a = bluetoothAdapter ?: return
        if (!a.isEnabled) enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        else startServerAndScan()
    }

    @SuppressLint("MissingPermission")
    private fun startServerAndScan() {
        startServer()
        val a = bluetoothAdapter ?: return
        deviceList.clear(); deviceNames.clear()
        a.bondedDevices?.forEach { d ->
            deviceList.add(d); deviceNames.add("${d.name ?: "مقترن"}\n${d.address}")
        }
        listAdapter.notifyDataSetChanged()
        if (a.isDiscovering) a.cancelDiscovery()
        a.startDiscovery()
        updateStatus("جارٍ البحث عن الهواتف القريبة...")
    }

    private fun startServer() { if (acceptThread == null) acceptThread = AcceptThread().also { it.start() } }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(d: BluetoothDevice) {
        bluetoothAdapter?.cancelDiscovery(); connectThread?.cancel(); connectedThread?.cancel()
        updateStatus("جارٍ الاتصال بـ ${d.name ?: d.address}...")
        connectThread = ConnectThread(d).also { it.start() }
    }

    @SuppressLint("MissingPermission")
    private fun manageSocket(s: BluetoothSocket) {
        connectedThread?.cancel()
        connectedThread = ConnectedThread(s).also { it.start() }
        val name = s.remoteDevice?.name ?: s.remoteDevice?.address ?: "جهاز"
        updateStatus("متصل بنجاح مع: $name")
        appendLog("--- تم الاتصال مع $name ---")
    }

    private fun disconnectAll() {
        connectThread?.cancel(); connectThread = null
        connectedThread?.cancel(); connectedThread = null
    }

    private fun updateStatus(m: String) = runOnUiThread { binding.tvStatus.text = "الحالة: $m" }

    private fun appendLog(l: String) = runOnUiThread {
        if (!::chatContainer.isInitialized) {
            binding.tvChatLog.append("$l\n")
            return@runOnUiThread
        }
        val tv = TextView(this).apply {
            text = l
            setTextColor(binding.tvChatLog.currentTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, binding.tvChatLog.textSize)
            gravity = binding.tvChatLog.gravity
            setPadding(0, dp(4), 0, dp(4))
        }
        chatContainer.addView(tv)
        scrollToBottom()
    }

    private fun appendImage(caption: String, bitmap: Bitmap?, imageUri: Uri?) = runOnUiThread {
        if (!::chatContainer.isInitialized) {
            binding.tvChatLog.append("$caption\n")
            return@runOnUiThread
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val label = TextView(this).apply {
            text = caption
            setTextColor(binding.tvChatLog.currentTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, binding.tvChatLog.textSize)
            gravity = binding.tvChatLog.gravity
            setPadding(0, 0, 0, dp(4))
        }
        wrapper.addView(label)

        if (bitmap != null) {
            val iv = ImageView(this).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(dp(220), dp(220))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#EEEEEE"))
                }
                clipToOutline = true
                if (imageUri != null) {
                    setOnClickListener { openImageUri(imageUri) }
                }
            }
            wrapper.addView(iv)
        }

        chatContainer.addView(wrapper)
        scrollToBottom()
    }

    private fun openImageUri(uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "الصورة محفوظة في Download/OfflineMesh", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isImageName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
               lower.endsWith(".png") || lower.endsWith(".webp") ||
               lower.endsWith(".gif") || lower.endsWith(".bmp") ||
               lower.endsWith(".heic")
    }

    private fun decodeThumbnailFromBytes(bytes: ByteArray, reqSize: Int = 480): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.inSampleSize = calculateInSampleSize(opts, reqSize, reqSize)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) { null }
    }

    private fun decodeThumbnailFromUri(uri: Uri, reqSize: Int = 480): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            opts.inSampleSize = calculateInSampleSize(opts, reqSize, reqSize)
            opts.inJustDecodeBounds = false
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Exception) { null }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.outHeight to options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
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
        }
        fun cancel() { try { srv?.close() } catch (_: IOException) {} }
    }

    @SuppressLint("MissingPermission")
    private inner class ConnectThread(d: BluetoothDevice) : Thread() {
        private val sock: BluetoothSocket? = try { d.createRfcommSocketToServiceRecord(appUuid) } catch (_: IOException) { null }
        override fun run() {
            val s = sock ?: return
            try { s.connect(); manageSocket(s) }
            catch (_: IOException) { updateStatus("فشل الاتصال: افتح التطبيق في الهاتف الآخر"); try { s.close() } catch (_: IOException) {} }
        }
        fun cancel() { try { sock?.close() } catch (_: IOException) {} }
    }

    private inner class ConnectedThread(private val sock: BluetoothSocket) : Thread() {
        private val inS = DataInputStream(BufferedInputStream(sock.inputStream))
        private val outS = DataOutputStream(BufferedOutputStream(sock.outputStream))

        override fun run() {
            while (!isInterrupted) {
                try {
                    when (inS.readInt()) {
                        1 -> appendLog("الطرف الآخر: ${inS.readUTF()}")
                        2 -> receiveFile(inS.readUTF(), inS.readLong())
                    }
                } catch (_: IOException) { updateStatus("انقطع الاتصال"); break }
            }
        }

        fun sendText(txt: String) {
            try {
                synchronized(outS) { outS.writeInt(1); outS.writeUTF(txt); outS.flush() }
                appendLog("أنا: $txt")
            } catch (_: IOException) { updateStatus("تعذّر إرسال الرسالة") }
        }

        fun sendFile(uri: Uri) {
            try {
                val name = getFileName(uri)
                val mime = contentResolver.getType(uri) ?: ""
                updateStatus("جارٍ إرسال: $name...")
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
                synchronized(outS) {
                    outS.writeInt(2); outS.writeUTF(name); outS.writeLong(bytes.size.toLong()); outS.write(bytes); outS.flush()
                }
                updateStatus("تم إرسال الملف بنجاح")
                if (isImageName(name) || mime.startsWith("image/")) {
                    val thumb = decodeThumbnailFromBytes(bytes)
                    appendImage("أرسلت صورة: $name (${bytes.size / 1024} KB)", thumb, uri)
                } else {
                    appendLog("أرسلت ملفاً: $name (${bytes.size / 1024} KB)")
                }
            } catch (_: Exception) { updateStatus("فشل إرسال الملف") }
        }

        private fun receiveFile(name: String, size: Long) {
            updateStatus("جارٍ استقبال: $name...")
            try {
                val mime = URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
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
                updateStatus("حُفظ في Download/OfflineMesh")

                if (isImageName(name)) {
                    val targetUri = savedUri ?: savedFile?.let { Uri.fromFile(it) }
                    val thumb = targetUri?.let { decodeThumbnailFromUri(it) }
                    appendImage("استلمت صورة: $name", thumb, targetUri)
                } else {
                    appendLog("استلمت ملفاً: $name")
                }
            } catch (_: Exception) { updateStatus("خطأ في حفظ الملف") }
        }

        private fun getFileName(uri: Uri): String {
            var res = "file_${System.currentTimeMillis()}"
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx != -1 && c.moveToFirst()) res = c.getString(idx) ?: res
            }
            return res
        }

        fun cancel() { try { sock.close() } catch (_: IOException) {} }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(discoveryReceiver) } catch (_: Exception) {}
        acceptThread?.cancel(); disconnectAll()
    }
}
