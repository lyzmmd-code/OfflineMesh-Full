package com.offlinemesh.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.offlinemesh.app.databinding.ActivityMainBinding
import java.io.*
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
    private fun appendLog(l: String) = runOnUiThread { binding.tvChatLog.append("$l\n") }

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
                updateStatus("جارٍ إرسال: $name...")
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
                synchronized(outS) {
                    outS.writeInt(2); outS.writeUTF(name); outS.writeLong(bytes.size.toLong()); outS.write(bytes); outS.flush()
                }
                updateStatus("تم إرسال الملف بنجاح")
                appendLog("أرسلت ملفاً: $name (${bytes.size / 1024} KB)")
            } catch (_: Exception) { updateStatus("فشل إرسال الملف") }
        }

        private fun receiveFile(name: String, size: Long) {
            updateStatus("جارٍ استقبال: $name...")
            try {
                val out = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OfflineMesh")
                    }
                    contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.let { contentResolver.openOutputStream(it) }
                } else {
                    val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OfflineMesh").apply { mkdirs() }
                    FileOutputStream(File(dir, name))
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
                appendLog("استلمت ملفاً: $name")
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
