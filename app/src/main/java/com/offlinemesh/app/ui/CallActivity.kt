package com.offlinemesh.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class CallActivity : AppCompatActivity() {

    private lateinit var tvPeerName: TextView
    private lateinit var tvAvatar: TextView
    private lateinit var tvCallStatus: TextView
    private lateinit var incomingRow: LinearLayout
    private lateinit var activeRow: LinearLayout
    private lateinit var btnMute: TextView
    private lateinit var btnSpeaker: TextView

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (MeshService.callState == MeshService.CALL_ACTIVE && MeshService.callStartTime > 0L) {
                val sec = (System.currentTimeMillis() - MeshService.callStartTime) / 1000L
                val mm = sec / 60L
                val ss = sec % 60L
                tvCallStatus.text = String.format("%02d:%02d", mm, ss)
                timerHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CALL_ACCEPT
            })
        } else {
            Toast.makeText(this, "يجب منح إذن الميكروفون للرد على المكالمة", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildCallUi()
    }

    override fun onResume() {
        super.onResume()
        MeshService.onCallStateChanged = { syncUiWithService() }
        syncUiWithService()
    }

    override fun onPause() {
        super.onPause()
        MeshService.onCallStateChanged = null
        timerHandler.removeCallbacks(timerRunnable)
    }

    private fun buildCallUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#0B141A"))
            setPadding(dp(24), dp(48), dp(24), dp(42))
        }

        val tvHeader = TextView(this).apply {
            text = "🔒 مكالمة صوتية مباشرة عبر البلوتوث"
            textSize = 13f
            setTextColor(Color.parseColor("#8696A0"))
        }
        root.addView(tvHeader)

        val topSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, dp(42))
        }
        root.addView(topSpacer)

        tvAvatar = TextView(this).apply {
            text = "؟"
            textSize = 42f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#00897B"))
            }
        }
        root.addView(tvAvatar)

        tvPeerName = TextView(this).apply {
            text = "مكالمة"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        }
        root.addView(tvPeerName)

        tvCallStatus = TextView(this).apply {
            text = "جارٍ الاتصال..."
            textSize = 16f
            setTextColor(Color.parseColor("#25D366"))
            gravity = Gravity.CENTER
        }
        root.addView(tvCallStatus)

        val midSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        }
        root.addView(midSpacer)

        // أزرار المكالمة الواردة (رد / رفض)
        incomingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        val btnReject = createCircleButton("✕", "#E53935", dp(72)) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CALL_END
            })
            finish()
        }
        val midGap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), 1)
        }
        val btnAccept = createCircleButton("📞", "#25D366", dp(72)) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startService(Intent(this, MeshService::class.java).apply {
                    action = MeshService.ACTION_CALL_ACCEPT
                })
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        incomingRow.addView(btnReject)
        incomingRow.addView(midGap)
        incomingRow.addView(btnAccept)
        root.addView(incomingRow)

        // أزرار المكالمة الجارية أو الصادرة (كتم / مكبر الصوت / إنهاء)
        activeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        btnMute = createCircleButton("🎙️", "#2A3942", dp(62)) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CALL_TOGGLE_MUTE
            })
        }
        val gap1 = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(26), 1) }

        val btnHangup = createCircleButton("📵", "#E53935", dp(72)) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CALL_END
            })
            finish()
        }
        val gap2 = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(26), 1) }

        btnSpeaker = createCircleButton("🔊", "#2A3942", dp(62)) {
            startService(Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_CALL_TOGGLE_SPEAKER
            })
        }

        activeRow.addView(btnMute)
        activeRow.addView(gap1)
        activeRow.addView(btnHangup)
        activeRow.addView(gap2)
        activeRow.addView(btnSpeaker)
        root.addView(activeRow)

        setContentView(root)
    }

    private fun syncUiWithService() {
        val state = MeshService.callState
        if (state == MeshService.CALL_IDLE) {
            timerHandler.removeCallbacks(timerRunnable)
            finish()
            return
        }

        val name = MeshService.callPeerName.ifBlank { MeshService.callPeerAddress }
        tvPeerName.text = name
        tvAvatar.text = name.take(1).uppercase()

        when (state) {
            MeshService.CALL_OUTGOING -> {
                tvCallStatus.text = "يرن لدى الطرف الآخر..."
                incomingRow.visibility = View.GONE
                activeRow.visibility = View.VISIBLE
            }
            MeshService.CALL_INCOMING -> {
                tvCallStatus.text = "مكالمة صوتية واردة..."
                incomingRow.visibility = View.VISIBLE
                activeRow.visibility = View.GONE
            }
            MeshService.CALL_ACTIVE -> {
                incomingRow.visibility = View.GONE
                activeRow.visibility = View.VISIBLE
                timerHandler.removeCallbacks(timerRunnable)
                timerHandler.post(timerRunnable)
            }
        }

        updateToggleColor(btnMute, MeshService.isMuted)
        updateToggleColor(btnSpeaker, MeshService.isSpeakerOn)
    }

    private fun updateToggleColor(btn: TextView, active: Boolean) {
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (active) "#00A884" else "#2A3942"))
        }
    }

    private fun createCircleButton(label: String, hexColor: String, sizePx: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(hexColor))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
