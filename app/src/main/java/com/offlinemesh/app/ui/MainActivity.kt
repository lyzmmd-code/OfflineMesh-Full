package com.offlinemesh.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.offlinemesh.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var bluetoothAdapter: BluetoothAdapter? = null
    private val deviceList = mutableListOf<BluetoothDevice>()
    private val deviceNames = mutableListOf<String>()
    private lateinit var listAdapter: ArrayAdapter<String>
    private lateinit var chatsListBox: LinearLayout

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        val btGranted = btPermissions().all { res[it] == true || ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        if (btGranted) {
            requestBatteryExemptionOnce()
            ensureBluetoothEnabledAndStart()
        } else {
            Toast.makeText(this, "يرجى منح أذونات البلوتوث", Toast.LENGTH_LONG).show()
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (bluetoothAdapter?.isEnabled == true) {
            MeshService.startServiceSafely(this)
            startDiscoveryScan()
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
                    deviceNames.add("${d.name ?: "جهاز قريب"}\n${d.address}")
                    listAdapter.notifyDataSetChanged()
                }
            } else if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) {
                binding.tvStatus.text = "الحالة: انتهى الفحص. اضغط على أي جهاز لربطه"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupChatsUi()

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
            if (hasBtPermissions()) ensureBluetoothEnabledAndStart() else requestAllPermissions()
        }

        binding.btnDiscoverable.setOnClickListener {
            if (!hasBtPermissions()) { requestAllPermissions(); return@setOnClickListener }
            val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            enableBtLauncher.launch(i)
        }

        binding.lvDevices.setOnItemClickListener { _, _, pos, _ ->
            if (pos in deviceList.indices) openChatWithDevice(deviceList[pos])
        }

        if (!hasAllPermissions()) {
            requestAllPermissions()
        } else {
            requestBatteryExemptionOnce()
            if (bluetoothAdapter?.isEnabled == true) MeshService.startServiceSafely(this)
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasBtPermissions() && bluetoothAdapter?.isEnabled == true) {
            MeshService.startServiceSafely(this)
        }
        MeshService.onStateChanged = {
            updateTopStatus()
            renderChatsList()
        }
        updateTopStatus()
        renderChatsList()
    }

    override fun onPause() {
        super.onPause()
        MeshService.onStateChanged = null
    }

    private fun updateTopStatus() {
        val peers = MeshService.connectedPeers.size
        val relayed = MeshService.relayedMessagesCount
        val meshStats = if (peers > 0 || relayed > 0) " | متصل: $peers | مُمرّر: $relayed" else ""
        binding.tvStatus.text = "الحالة: ${MeshService.statusText}$meshStats"
    }

    private fun requestBatteryExemptionOnce() {
        val prefs = getSharedPreferences("offlinemesh_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_battery_opt", false)) return
        prefs.edit().putBoolean("asked_battery_opt", true).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                } catch (_: Exception) { }
            }
        }
    }

    private fun setupChatsUi() {
        (binding.etMessage.parent as? View)?.visibility = View.GONE
        (binding.btnSendFile.parent as? View)?.visibility = View.GONE

        val sv = binding.tvChatLog.parent as? ScrollView ?: return
        sv.removeAllViews()
        chatsListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        sv.addView(chatsListBox)
    }

    private fun renderChatsList() {
        if (!::chatsListBox.isInitialized) return
        val chats = ChatStore.getAllChats(this)
        chatsListBox.removeAllViews()

        val header = TextView(this).apply {
            text = "💬 المحادثات (${chats.size})"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#075E54"))
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        chatsListBox.addView(header)

        if (chats.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد محادثات بعد.\nاضغط (فحص الأجهزة) واختر هاتفاً لبدء الدردشة."
                textSize = 13f
                setTextColor(Color.GRAY)
                setPadding(dp(6), dp(12), dp(6), dp(12))
            }
            chatsListBox.addView(empty)
            return
        }

        for (c in chats) {
            val isDirectOnline = MeshService.isPeerConnected(c.address)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, ChatActivity::class.java).apply {
                        putExtra(MeshService.EXTRA_ADDRESS, c.address)
                        putExtra(MeshService.EXTRA_NAME, c.name)
                    })
                }
            }

            val avatar = TextView(this).apply {
                text = c.name.take(1).uppercase()
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(when {
                        isDirectOnline -> "#128C7E"
                        c.hops > 1 -> "#0288D1"
                        else -> "#607D8B"
                    }))
                }
            }
            row.addView(avatar)

            val center = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                }
            }
            val badgeText = when {
                isDirectOnline -> "  🟢"
                c.hops > 1 -> "  🔗 (${c.hops} قفزات)"
                else -> ""
            }
            val tvTitle = TextView(this).apply {
                text = c.name + badgeText
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#111111"))
            }
            val tvLast = TextView(this).apply {
                text = c.lastMessage
                textSize = 13f
                maxLines = 1
                setTextColor(Color.parseColor("#667781"))
            }
            center.addView(tvTitle)
            center.addView(tvLast)
            row.addView(center)

            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val tvTime = TextView(this).apply {
                text = ChatStore.formatTime(c.lastTimestamp)
                textSize = 11f
                setTextColor(Color.parseColor(if (c.unreadCount > 0) "#25D366" else "#667781"))
            }
            right.addView(tvTime)

            if (c.unreadCount > 0) {
                val badge = TextView(this).apply {
                    text = c.unreadCount.toString()
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { topMargin = dp(4) }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#25D366"))
                    }
                }
                right.addView(badge)
            }
            row.addView(right)
            chatsListBox.addView(row)

            val divider = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                setBackgroundColor(Color.parseColor("#EEEEEE"))
            }
            chatsListBox.addView(divider)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openChatWithDevice(device: BluetoothDevice) {
        bluetoothAdapter?.cancelDiscovery()
        val name = device.name ?: device.address
        ChatStore.ensureContact(this, device.address, name, 1)

        if (!MeshService.isPeerConnected(device.address)) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CONNECT
                putExtra(MeshService.EXTRA_ADDRESS, device.address)
            })
        }

        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra(MeshService.EXTRA_ADDRESS, device.address)
            putExtra(MeshService.EXTRA_NAME, name)
        })
    }

    private fun btPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun allPermissions(): Array<String> {
        val list = btPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        return list.toTypedArray()
    }

    private fun hasBtPermissions() = btPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasAllPermissions() = allPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestAllPermissions() = permissionLauncher.launch(allPermissions())

    @SuppressLint("MissingPermission")
    private fun ensureBluetoothEnabledAndStart() {
        val a = bluetoothAdapter ?: return
        if (!a.isEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            MeshService.startServiceSafely(this)
            startDiscoveryScan()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startDiscoveryScan() {
        val a = bluetoothAdapter ?: return
        deviceList.clear(); deviceNames.clear()
        a.bondedDevices?.forEach { d ->
            deviceList.add(d); deviceNames.add("${d.name ?: "مقترن"}\n${d.address}")
        }
        listAdapter.notifyDataSetChanged()
        if (a.isDiscovering) a.cancelDiscovery()
        a.startDiscovery()
        binding.tvStatus.text = "الحالة: جارٍ البحث عن الهواتف القريبة..."
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(discoveryReceiver) } catch (_: Exception) {}
    }
}
    private fun allPermissions(): Array<String> {
        val list = btPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        list.add(Manifest.permission.RECORD_AUDIO)
        return list.toTypedArray()
    }
