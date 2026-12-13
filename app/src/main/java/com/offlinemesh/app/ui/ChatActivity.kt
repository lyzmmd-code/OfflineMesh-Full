package com.offlinemesh.app.ui

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class ChatActivity : AppCompatActivity() {

    private lateinit var peerAddress: String
    private lateinit var peerName: String

    private lateinit var tvSubtitle: TextView
    private lateinit var btnConnToggle: TextView
    private lateinit var messagesBox: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var etMsg: EditText

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val i = Intent(this, MeshService::class.java).apply {
                action = MeshService.ACTION_QUEUE_FILE
                putExtra(MeshService.EXTRA_ADDRESS, peerAddress)
                putExtra(MeshService.EXTRA_NAME, peerName)
                putExtra(MeshService.EXTRA_URI, uri.toString())
            }
            startService(i)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) initiateVoiceCall()
        else Toast.makeText(this, "يرجى منح إذن الميكروفون لإجراء مكالمة", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        peerAddress = intent.getStringExtra(MeshService.EXTRA_ADDRESS) ?: ""
        peerName = intent.getStringExtra(MeshService.EXTRA_NAME) ?: peerAddress

        buildWhatsappUi()
        renderMessages()
    }

    override fun onResume() {
        super.onResume()
        MeshService.activeChatAddress = peerAddress
        ChatStore.markAsRead(this, peerAddress)
        MeshService.onStateChanged = {
            ChatStore.markAsRead(this, peerAddress)
            updateHeaderState()
            renderMessages()
        }
        updateHeaderState()
        renderMessages()
    }

    override fun onPause() {
        super.onPause()
        if (MeshService.activeChatAddress == peerAddress) MeshService.activeChatAddress = null
        MeshService.onStateChanged = null
    }

    private fun initiateVoiceCall() {
        if (!MeshService.isPeerConnected(peerAddress)) {
            Toast.makeText(this, "اضغط (اتصال) أولاً حتى يصبح متصلاً مباشرة 🟢", Toast.LENGTH_LONG).show()
            return
        }
        startService(Intent(this, MeshService::class.java).apply {
            action = MeshService.ACTION_CALL_START
            putExtra(MeshService.EXTRA_ADDRESS, peerAddress)
            putExtra(MeshService.EXTRA_NAME, peerName)
        })
        startActivity(Intent(this, CallActivity::class.java))
    }

    private fun buildWhatsappUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#ECE5DD"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#075E54"))
            setPadding(dp(10), dp(10), dp(12), dp(10))
        }

        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(4), dp(10), dp(4))
            setOnClickListener { finish() }
        }
        topBar.addView(btnBack)

        val avatar = TextView(this).apply {
            text = peerName.take(1).uppercase()
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#075E54"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#DCF8C6"))
            }
        }
        topBar.addView(avatar)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        }
        val tvName = TextView(this).apply {
            text = peerName
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        tvSubtitle = TextView(this).apply {
            text = "في انتظار الاتصال"
            textSize = 11f
            setTextColor(Color.parseColor("#D0ECE8"))
            maxLines = 1
        }
        titleCol.addView(tvName)
        titleCol.addView(tvSubtitle)
        topBar.addView(titleCol)

        val btnCall = TextView(this).apply {
            text = "📞"
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginEnd = dp(6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#128C7E"))
            }
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@ChatActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    initiateVoiceCall()
                } else {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
        topBar.addView(btnCall)

        btnConnToggle = TextView(this).apply {
            text = "اتصال"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#128C7E"))
            }
            setOnClickListener {
                if (MeshService.isPeerConnected(peerAddress)) {
                    startService(Intent(this@ChatActivity, MeshService::class.java).apply {
                        action = MeshService.ACTION_DISCONNECT
                        putExtra(MeshService.EXTRA_ADDRESS, peerAddress)
                    })
                } else {
                    startService(Intent(this@ChatActivity, MeshService::class.java).apply {
                        action = MeshService.ACTION_CONNECT
                        putExtra(MeshService.EXTRA_ADDRESS, peerAddress)
                    })
                }
            }
        }
        topBar.addView(btnConnToggle)
        root.addView(topBar)

        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        messagesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(messagesBox)
        root.addView(scrollView)

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
            setBackgroundColor(Color.parseColor("#F0F0F0"))
        }

        val btnAttach = TextView(this).apply {
            text = "📎"
            textSize = 22f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { filePicker.launch("*/*") }
        }
        bottomBar.addView(btnAttach)

        etMsg = EditText(this).apply {
            hint = "اكتب رسالة..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            textSize = 15f
            setTextColor(Color.BLACK)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(6)
            }
        }
        bottomBar.addView(etMsg)

        val btnSend = TextView(this).apply {
            text = "➤"
            textSize = 19f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#00897B"))
            }
            setOnClickListener {
                val txt = etMsg.text.toString().trim()
                if (txt.isEmpty()) return@setOnClickListener
                etMsg.setText("")
                startService(Intent(this@ChatActivity, MeshService::class.java).apply {
                    action = MeshService.ACTION_QUEUE_TEXT
                    putExtra(MeshService.EXTRA_ADDRESS, peerAddress)
                    putExtra(MeshService.EXTRA_NAME, peerName)
                    putExtra(MeshService.EXTRA_TEXT, txt)
                })
            }
        }
        bottomBar.addView(btnSend)
        root.addView(bottomBar)

        setContentView(root)
    }

    private fun updateHeaderState() {
        val count = MeshService.connectedPeers.size
        val direct = MeshService.isPeerConnected(peerAddress)
        tvSubtitle.text = when {
            direct -> "متصل مباشرة 🟢"
            count > 0 -> "متاح للتمرير عبر $count هواتف 🔗"
            else -> "غير متصل"
        }
        btnConnToggle.text = if (direct) "قطع" else "اتصال"
    }

    private fun renderMessages() {
        val list = ChatStore.getMessages(this, peerAddress)
        messagesBox.removeAllViews()

        for (m in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = if (m.isMine) Gravity.END else Gravity.START
                setPadding(0, dp(3), 0, dp(3))
            }

            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor(if (m.isMine) "#DCF8C6" else "#FFFFFF"))
                }
            }

            if (m.isImage && m.thumbPath != null && File(m.thumbPath).exists()) {
                val bmp = BitmapFactory.decodeFile(m.thumbPath)
                if (bmp != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(dp(210), dp(210)).apply {
                            bottomMargin = dp(4)
                        }
                        setOnClickListener { openFullImage(m.fullUri, m.thumbPath) }
                    }
                    bubble.addView(iv)
                }
            }

            val tvText = TextView(this).apply {
                text = m.text
                textSize = 15f
                setTextColor(Color.parseColor("#111111"))
            }
            bubble.addView(tvText)

            val tick = when {
                !m.isMine -> ""
                m.status == "pending" -> " 🕒"
                m.status == "delivered" -> " ✓✓"
                else -> " ✓"
            }
            val tvTime = TextView(this).apply {
                text = ChatStore.formatTime(m.timestamp) + tick
                textSize = 10f
                setTextColor(Color.parseColor(if (m.status == "delivered") "#0288D1" else "#667781"))
                gravity = Gravity.END
            }
            bubble.addView(tvTime)

            row.addView(bubble)
            messagesBox.addView(row)
        }
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun openFullImage(uriStr: String?, fallbackPath: String) {
        try {
            if (!uriStr.isNullOrBlank() && uriStr.startsWith("content://")) {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(uriStr), "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
                return
            }
        } catch (_: Exception) { }

        val filePath = if (!uriStr.isNullOrBlank() && File(uriStr).exists()) uriStr else fallbackPath
        val bmp = BitmapFactory.decodeFile(filePath) ?: return
        Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            val iv = ImageView(this@ChatActivity).apply {
                setImageBitmap(bmp)
                setBackgroundColor(Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { dismiss() }
            }
            setContentView(iv)
            show()
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
