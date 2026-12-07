package com.assistant.silentpro

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var historyDb: HistoryDatabase
    private lateinit var tvStatusSummary: TextView
    private lateinit var tvHistoryList: TextView
    private lateinit var etApiKey: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        historyDb = HistoryDatabase(this)
        tvStatusSummary = findViewById(R.id.tv_status_summary)
        tvHistoryList = findViewById(R.id.tv_history_list)
        etApiKey = findViewById(R.id.et_api_key)

        val prefs = getSharedPreferences("SilentAIPrefs", Context.MODE_PRIVATE)
        etApiKey.setText(prefs.getString("gemini_api_key", ""))

        val switchSafety = findViewById<SwitchCompat>(R.id.switch_safety_guard)
        val switchTts = findViewById<SwitchCompat>(R.id.switch_tts_voice)
        switchSafety.isChecked = prefs.getBoolean("safety_guard_enabled", true)
        switchTts.isChecked = prefs.getBoolean("tts_voice_enabled", false)

        switchSafety.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("safety_guard_enabled", isChecked).apply()
        }
        switchTts.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("tts_voice_enabled", isChecked).apply()
        }

        findViewById<Button>(R.id.btn_grant_permissions).setOnClickListener {
            requestAllRuntimePermissions()
        }

        findViewById<Button>(R.id.btn_open_accessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "তালিকা থেকে SilentAgent Pro চালু করুন", Toast.LENGTH_LONG).show()
        }

        findViewById<Button>(R.id.btn_battery_opt).setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        findViewById<Button>(R.id.btn_save_key).setOnClickListener {
            val key = etApiKey.text.toString().trim()
            if (key.isEmpty()) {
                Toast.makeText(this, "আগে API Key পেস্ট করুন", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putString("gemini_api_key", key).apply()
                Toast.makeText(this, "API Key সেভ হয়েছে!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btn_test_key).setOnClickListener {
            val key = etApiKey.text.toString().trim()
            if (key.isEmpty()) {
                Toast.makeText(this, "টেস্ট করার আগে API Key দিন", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putString("gemini_api_key", key).apply()
                testGeminiApiKey(key)
            }
        }

        findViewById<Button>(R.id.btn_start_bubble).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(intent)
                Toast.makeText(this, "Display over other apps অনুমতি চালু করুন", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestAllRuntimePermissions()
                return@setOnClickListener
            }
            val serviceIntent = Intent(this, FloatingService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Toast.makeText(this, "ফ্লোটিং বাবল চালু হয়েছে!", Toast.LENGTH_SHORT).show()
            updateStatusBoard()
        }

        findViewById<Button>(R.id.btn_stop_bubble).setOnClickListener {
            stopService(Intent(this, FloatingService::class.java))
            Toast.makeText(this, "ফ্লোটিং বাবল বন্ধ করা হয়েছে", Toast.LENGTH_SHORT).show()
            updateStatusBoard()
        }

        val etDirectCmd = findViewById<EditText>(R.id.et_direct_command)
        findViewById<Button>(R.id.btn_run_direct).setOnClickListener {
            val cmd = etDirectCmd.text.toString().trim()
            if (cmd.isEmpty()) return@setOnClickListener
            etDirectCmd.setText("")
            if (!FloatingService.isRunning) {
                val startIntent = Intent(this, FloatingService::class.java).apply {
                    putExtra(FloatingService.EXTRA_COMMAND_TEXT, cmd)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(startIntent)
                } else {
                    startService(startIntent)
                }
            } else {
                val broadcast = Intent(FloatingService.ACTION_EXECUTE_TEXT).apply {
                    setPackage(packageName)
                    putExtra(FloatingService.EXTRA_COMMAND_TEXT, cmd)
                }
                sendBroadcast(broadcast)
            }
            Toast.makeText(this, "কমান্ড পাঠানো হয়েছে...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btn_refresh_history).setOnClickListener {
            loadHistoryLogs()
            updateStatusBoard()
        }

        findViewById<Button>(R.id.btn_clear_history).setOnClickListener {
            historyDb.clearHistory()
            loadHistoryLogs()
            Toast.makeText(this, "হিস্ট্রি মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatusBoard()
        loadHistoryLogs()
    }

    private fun updateStatusBoard() {
        val overlayOk = Settings.canDrawOverlays(this)
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val accOk = AgentAccessibilityService.isServiceEnabled()
        val bubbleOk = FloatingService.isRunning
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)

        val statusText = """
            • ওভারলে পারমিশন: ${if (overlayOk) "✅ চালু" else "❌ বন্ধ (Allow restricted settings চেক করুন)"}
            • মাইক্রোফোন পারমিশন: ${if (micOk) "✅ চালু" else "❌ বন্ধ"}
            • স্ক্রিন রিডার (Accessibility): ${if (accOk) "✅ সক্রিয়" else "❌ বন্ধ (স্ক্রিন পড়তে এটি চালু করুন)"}
            • ফ্লোটিং বাবল সার্ভিস: ${if (bubbleOk) "✅ চলছে" else "⏸️ বন্ধ আছে"}
            • ব্যাটারি অপ্টিমাইজেশন বাইপাস: ${if (batteryOk) "✅ চালু" else "⚠️ সাধারণ"}
        """.trimIndent()
        tvStatusSummary.text = statusText
    }

    private fun loadHistoryLogs() {
        val records = historyDb.getAllRecords()
        if (records.isEmpty()) {
            tvHistoryList.text = "এখনো কোনো কনভারসেশন বা অ্যাকশন রেকর্ড নেই।"
            return
        }
        val sb = StringBuilder()
        for (rec in records.take(30)) {
            val icon = when (rec.status) {
                "SUCCESS" -> "✅"
                "CANCELLED" -> "⚠️"
                else -> "❌"
            }
            sb.appendLine("$icon [${rec.timestamp}]")
            sb.appendLine("   🗣️ কমান্ড: ${rec.userCommand}")
            sb.appendLine("   ⚡ অ্যাকশন: ${rec.actionSummary} (${rec.status})")
            sb.appendLine("----------------------------------------")
        }
        tvHistoryList.text = sb.toString().trim()
    }

    private fun requestAllRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 200)
    }

    private fun testGeminiApiKey(apiKey: String) {
        Toast.makeText(this, "API Key যাচাই করা হচ্ছে...", Toast.LENGTH_SHORT).show()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.doOutput = true

                val body = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", "Reply with OK"))
                            })
                        })
                    })
                }
                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                val codeRes = conn.responseCode
                withContext(Dispatchers.Main) {
                    if (codeRes == 200) {
                        Toast.makeText(this@MainActivity, "✅ API Key একদম সঠিক ও সচল!", Toast.LENGTH_LONG).show()
                    } else {
                        val err = conn.errorStream?.bufferedReader()?.readText() ?: "HTTP $codeRes"
                        Toast.makeText(this@MainActivity, "❌ API Error ($codeRes): ${err.take(90)}", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "❌ কানেকশন এরর: ${e.javaClass.simpleName}: ${e.message ?: "No detail"}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
