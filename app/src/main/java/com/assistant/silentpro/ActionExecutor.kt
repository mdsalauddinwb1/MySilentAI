package com.assistant.silentpro

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ActionExecutor(private val context: Context) {

    private val historyDb = HistoryDatabase(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("bn", "BD"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.ENGLISH)
                }
                ttsReady = true
            }
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }

    fun executeActions(userCommand: String, actions: JSONArray) {
        if (actions.length() == 0) return

        CoroutineScope(Dispatchers.Main).launch {
            for (i in 0 until actions.length()) {
                val action = actions.getJSONObject(i)
                val type = action.optString("type", "")
                val requiresConfirm = action.optBoolean("requires_confirm", false)
                val prefs = context.getSharedPreferences("SilentAIPrefs", Context.MODE_PRIVATE)
                val safetyEnabled = prefs.getBoolean("safety_guard_enabled", true)

                if (requiresConfirm && safetyEnabled) {
                    val desc = buildActionDescription(action)
                    showConfirmationOverlay(userCommand, desc) { approved ->
                        if (approved) {
                            val result = performSingleAction(action)
                            historyDb.insertRecord(userCommand, result.second, if (result.first) "SUCCESS" else "FAILED")
                        } else {
                            showToast("কাজটি বাতিল করা হয়েছে।")
                            historyDb.insertRecord(userCommand, "Cancelled by user: $desc", "CANCELLED")
                        }
                    }
                } else {
                    val result = performSingleAction(action)
                    historyDb.insertRecord(userCommand, result.second, if (result.first) "SUCCESS" else "FAILED")
                }

                if (i < actions.length() - 1) {
                    delay(1200)
                }
            }
        }
    }

    private fun buildActionDescription(action: JSONObject): String {
        return when (action.optString("type")) {
            "call" -> "কল করা হবে: ${action.optString("target")}"
            "whatsapp" -> "WhatsApp মেসেজ (${action.optString("target")}): \"${action.optString("message")}\""
            "sms" -> "SMS পাঠানো হবে (${action.optString("target")}): \"${action.optString("message")}\""
            "ui_click" -> "স্ক্রিনের বাটনে ক্লিক: \"${action.optString("target_text")}\""
            else -> "অ্যাকশন: ${action.optString("type")}"
        }
    }

    private fun performSingleAction(action: JSONObject): Pair<Boolean, String> {
        return when (action.optString("type")) {
            "open_app" -> openAppByName(action.optString("target"))
            "call" -> makePhoneCall(action.optString("target"))
            "whatsapp" -> openWhatsAppChat(action.optString("target"), action.optString("message"))
            "sms" -> sendSmsDirect(action.optString("target"), action.optString("message"))
            "search" -> searchWeb(action.optString("query"))
            "alarm" -> setAlarm(action.optInt("hour", 7), action.optInt("minute", 0))
            "note" -> saveTextNote(action.optString("content"))
            "settings" -> openSystemSettings(action.optString("target"))
            "ui_click" -> performUiClick(action.optString("target_text"))
            "ui_input" -> performUiInput(action.optString("text"), action.optString("hint"))
            "ui_scroll" -> performUiScroll(action.optString("direction", "down"))
            "ui_nav" -> performUiNav(action.optString("command", "back"))
            "speak_silent" -> deliverAnswer(action.optString("reply"))
            else -> Pair(false, "অজানা কমান্ড টাইপ")
        }
    }

    private fun openAppByName(appName: String): Pair<Boolean, String> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(intent, 0)
        val targetLower = appName.trim().lowercase()

        for (info in apps) {
            val label = info.loadLabel(pm).toString().lowercase()
            val pkg = info.activityInfo.packageName.lowercase()
            if (label.contains(targetLower) || pkg.contains(targetLower)) {
                val launchIntent = pm.getLaunchIntentForPackage(info.activityInfo.packageName)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                    return Pair(true, "Opened app: ${info.loadLabel(pm)}")
                }
            }
        }
        showToast("অ্যাপটি পাওয়া যায়নি: $appName")
        return Pair(false, "App not found: $appName")
    }

    private fun makePhoneCall(target: String): Pair<Boolean, String> {
        val number = resolvePhoneNumber(target)
        if (number.isEmpty()) {
            showToast("নম্বর পাওয়া যায়নি: $target")
            return Pair(false, "Contact not found: $target")
        }
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val callIntent = Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
            data = Uri.parse("tel:$number")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(callIntent)
        return Pair(true, "Called $target ($number)")
    }

    private fun openWhatsAppChat(target: String, message: String): Pair<Boolean, String> {
        val rawNumber = resolvePhoneNumber(target).replace("+", "").replace(" ", "").replace("-", "")
        if (rawNumber.isEmpty()) {
            showToast("WhatsApp নম্বর পাওয়া যায়নি: $target")
            return Pair(false, "WhatsApp contact not found: $target")
        }
        val formattedNumber = if (rawNumber.length == 10) "91$rawNumber" else rawNumber
        val encodedMsg = URLEncoder.encode(message, "UTF-8")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$formattedNumber&text=$encodedMsg")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            Pair(true, "Prepared WhatsApp message to $target")
        } catch (e: Exception) {
            showToast("WhatsApp ইনস্টল করা নেই বা খোলা যায়নি")
            Pair(false, "WhatsApp launch failed: ${e.message}")
        }
    }

    private fun sendSmsDirect(target: String, message: String): Pair<Boolean, String> {
        val number = resolvePhoneNumber(target)
        if (number.isEmpty()) {
            showToast("SMS নম্বর পাওয়া যায়নি: $target")
            return Pair(false, "SMS number not found: $target")
        }
        return try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                smsManager.sendTextMessage(number, null, message, null, null)
                showToast("$target-কে SMS পাঠানো হয়েছে।")
                Pair(true, "Sent SMS to $target ($number)")
            } else {
                val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                    putExtra("sms_body", message)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(smsIntent)
                Pair(true, "Opened SMS app for $target")
            }
        } catch (e: Exception) {
            showToast("SMS পাঠাতে ব্যর্থ: ${e.message}")
            Pair(false, "SMS failed: ${e.message}")
        }
    }

    private fun searchWeb(query: String): Pair<Boolean, String> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return Pair(true, "Searched Google: $query")
    }

    private fun setAlarm(hour: Int, minute: Int): Pair<Boolean, String> {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            showToast("অ্যালার্ম সেট হয়েছে: $hour:${String.format("%02d", minute)}")
            Pair(true, "Set alarm for $hour:${String.format("%02d", minute)}")
        } catch (e: Exception) {
            Pair(false, "Alarm failed: ${e.message}")
        }
    }

    private fun saveTextNote(content: String): Pair<Boolean, String> {
        return try {
            val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            if (!docsDir.exists()) docsDir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val file = File(docsDir, "SilentNote_$stamp.txt")
            file.writeText(content)
            showToast("নোট সেভ হয়েছে: Documents/${file.name}")
            Pair(true, "Saved note: ${file.name}")
        } catch (e: Exception) {
            val internalFile = File(context.filesDir, "note_${System.currentTimeMillis()}.txt")
            internalFile.writeText(content)
            showToast("নোট অ্যাপ স্টোরেজে সেভ হয়েছে।")
            Pair(true, "Saved internal note")
        }
    }

    private fun openSystemSettings(target: String): Pair<Boolean, String> {
        val action = when (target.lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        return Pair(true, "Opened settings: $target")
    }

    private fun performUiClick(targetText: String): Pair<Boolean, String> {
        val service = AgentAccessibilityService.instance
        if (service == null) {
            showToast("স্ক্রিনে ক্লিক করতে Accessibility সার্ভিস চালু করুন।")
            return Pair(false, "Accessibility service OFF for click: $targetText")
        }
        val ok = service.clickElementByText(targetText)
        if (!ok) showToast("স্ক্রিনে '$targetText' বাটনটি পাওয়া যায়নি।")
        return Pair(ok, if (ok) "Clicked screen element: $targetText" else "Element not found: $targetText")
    }

    private fun performUiInput(text: String, hint: String): Pair<Boolean, String> {
        val service = AgentAccessibilityService.instance
        if (service == null) {
            showToast("টাইপ করতে Accessibility সার্ভিস চালু করুন।")
            return Pair(false, "Accessibility service OFF for input")
        }
        val ok = service.inputTextToField(text, hint)
        if (!ok) showToast("স্ক্রিনে কোনো ইনপুট বক্স পাওয়া যায়নি।")
        return Pair(ok, if (ok) "Typed text into screen field" else "No editable field found")
    }

    private fun performUiScroll(direction: String): Pair<Boolean, String> {
        val service = AgentAccessibilityService.instance
            ?: return Pair(false, "Accessibility service OFF for scroll")
        val forward = direction.lowercase() != "up"
        val ok = service.scrollScreen(forward)
        return Pair(ok, if (ok) "Scrolled screen $direction" else "Screen not scrollable")
    }

    private fun performUiNav(command: String): Pair<Boolean, String> {
        val service = AgentAccessibilityService.instance
            ?: return Pair(false, "Accessibility service OFF for navigation")
        val ok = if (command.lowercase() == "home") service.performHome() else service.performBack()
        return Pair(ok, "Performed global nav: $command")
    }

    private fun deliverAnswer(reply: String): Pair<Boolean, String> {
        showOverlayReplyCard(reply)
        val prefs = context.getSharedPreferences("SilentAIPrefs", Context.MODE_PRIVATE)
        val ttsEnabled = prefs.getBoolean("tts_voice_enabled", false)
        if (ttsEnabled && ttsReady) {
            tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "silent_ai_tts")
        }
        return Pair(true, "Answer: $reply")
    }

    private fun resolvePhoneNumber(target: String): String {
        val cleaned = target.trim()
        if (cleaned.matches(Regex("^[+0-9\\s-]{6,}$"))) {
            return cleaned.replace("\\s".toRegex(), "")
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ""
        }
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            null
        )
        cursor?.use {
            val targetLower = cleaned.lowercase()
            while (it.moveToNext()) {
                val name = it.getString(0)?.lowercase() ?: ""
                val num = it.getString(1) ?: ""
                if (name.contains(targetLower)) {
                    return num.replace("\\s".toRegex(), "")
                }
            }
        }
        return ""
    }

    private fun showOverlayReplyCard(message: String) {
        if (!Settings.canDrawOverlays(context)) {
            showToast(message)
            return
        }
        mainHandler.post {
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.parseColor("#EE1A237E"))
                    setPadding(36, 28, 36, 28)
                }
                val title = TextView(context).apply {
                    text = "SilentAgent Pro"
                    setTextColor(Color.parseColor("#90CAF9"))
                    textSize = 12f
                }
                val body = TextView(context).apply {
                    text = message
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setPadding(0, 8, 0, 12)
                }
                val closeBtn = TextView(context).apply {
                    text = "বন্ধ করুন ✕"
                    setTextColor(Color.parseColor("#FFCC80"))
                    textSize = 13f
                    gravity = Gravity.END
                }
                card.addView(title)
                card.addView(body)
                card.addView(closeBtn)

                val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = 140
                }
                wm.addView(card, params)

                val removeRunnable = Runnable {
                    try { wm.removeView(card) } catch (_: Exception) {}
                }
                closeBtn.setOnClickListener {
                    mainHandler.removeCallbacks(removeRunnable)
                    removeRunnable.run()
                }
                mainHandler.postDelayed(removeRunnable, 7000)
            } catch (_: Exception) {
                showToast(message)
            }
        }
    }

    private fun showConfirmationOverlay(userCommand: String, actionDesc: String, onDecision: (Boolean) -> Unit) {
        if (!Settings.canDrawOverlays(context)) {
            onDecision(true)
            return
        }
        mainHandler.post {
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.parseColor("#F5212121"))
                    setPadding(40, 32, 40, 32)
                }
                val header = TextView(context).apply {
                    text = "⚠️ Safety Guard — অনুমতি দিন"
                    setTextColor(Color.parseColor("#FFB74D"))
                    textSize = 15f
                }
                val detail = TextView(context).apply {
                    text = "কমান্ড: \"$userCommand\"\n$actionDesc"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    setPadding(0, 14, 0, 20)
                }
                val btnRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                }
                val cancelBtn = Button(context).apply {
                    text = "Cancel"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#616161"))
                }
                val confirmBtn = Button(context).apply {
                    text = "Confirm"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#2E7D32"))
                }
                btnRow.addView(cancelBtn)
                btnRow.addView(confirmBtn)
                box.addView(header)
                box.addView(detail)
                box.addView(btnRow)

                val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                }
                wm.addView(box, params)

                cancelBtn.setOnClickListener {
                    try { wm.removeView(box) } catch (_: Exception) {}
                    onDecision(false)
                }
                confirmBtn.setOnClickListener {
                    try { wm.removeView(box) } catch (_: Exception) {}
                    onDecision(true)
                }
            } catch (_: Exception) {
                onDecision(true)
            }
        }
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
}
