package com.assistant.silentpro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingService : Service() {

    companion object {
        const val CHANNEL_ID = "SilentAgentProChannel"
        const val ACTION_EXECUTE_TEXT = "com.assistant.silentpro.EXECUTE_TEXT"
        const val EXTRA_COMMAND_TEXT = "command_text"
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var bubbleIcon: ImageView
    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var brain: GeminiBrain
    private lateinit var executor: ActionExecutor
    private lateinit var historyDb: HistoryDatabase
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var isListening = false

    private val textCommandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val cmd = intent?.getStringExtra(EXTRA_COMMAND_TEXT)?.trim() ?: return
            if (cmd.isNotEmpty()) {
                processUserCommand(cmd)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        brain = GeminiBrain(this)
        executor = ActionExecutor(this)
        historyDb = HistoryDatabase(this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SilentAgentPro::WakeLock")
        wakeLock?.acquire(60 * 60 * 1000L)

        createNotificationChannel()
        startForeground(101, buildNotification())
        setupFloatingBubble()
        setupSpeechRecognizer()

        val filter = IntentFilter(ACTION_EXECUTE_TEXT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(textCommandReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(textCommandReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val directCmd = intent?.getStringExtra(EXTRA_COMMAND_TEXT)?.trim()
        if (!directCmd.isNullOrEmpty()) {
            processUserCommand(directCmd)
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SilentAgent Pro Background Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SilentAgent Pro সক্রিয় আছে")
            .setContentText("ভাসমান বাবলে ট্যাপ করে ভয়েস কমান্ড দিন")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun setupFloatingBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        floatingView = LayoutInflater.from(this).inflate(R.layout.floating_bubble, null)
        bubbleIcon = floatingView.findViewById(R.id.bubble_icon)
        setBubbleStateColor(R.color.bubble_idle)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 260
        }

        windowManager.addView(floatingView, params)

        bubbleIcon.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(floatingView, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val diffX = abs(event.rawX - initialTouchX)
                        val diffY = abs(event.rawY - initialTouchY)
                        if (diffX < 12 && diffY < 12) {
                            toggleListening()
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun setBubbleStateColor(colorResId: Int) {
        val bg = bubbleIcon.background as? GradientDrawable
        bg?.setColor(ContextCompat.getColor(this, colorResId))
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "ডিভাইসে Speech Recognition সার্ভিস পাওয়া যায়নি", Toast.LENGTH_LONG).show()
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    setBubbleStateColor(R.color.bubble_listening)
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isListening = false
                    setBubbleStateColor(R.color.bubble_working)
                }

                override fun onError(error: Int) {
                    isListening = false
                    setBubbleStateColor(R.color.bubble_idle)
                    val errMsg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "কথা বোঝা যায়নি, আবার বলুন"
                        SpeechRecognizer.ERROR_NETWORK -> "ইন্টারনেট সংযোগ পরীক্ষা করুন"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "মাইক্রোফোন পারমিশন চালু নেই"
                        else -> "ভয়েস এরর কোড: $error"
                    }
                    Toast.makeText(this@FloatingService, errMsg, Toast.LENGTH_SHORT).show()
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spokenText = matches?.firstOrNull()?.trim() ?: ""
                    if (spokenText.isNotEmpty()) {
                        processUserCommand(spokenText)
                    } else {
                        setBubbleStateColor(R.color.bubble_idle)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun toggleListening() {
        if (isListening) {
            speechRecognizer?.stopListening()
            isListening = false
            setBubbleStateColor(R.color.bubble_idle)
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "মাইক্রোফোন চালু করা যায়নি: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun processUserCommand(commandText: String) {
        setBubbleStateColor(R.color.bubble_working)
        serviceScope.launch {
            val actions = brain.analyzeCommand(commandText)
            if (actions.length() > 0) {
                executor.executeActions(commandText, actions)
            }
            setBubbleStateColor(R.color.bubble_idle)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        try { unregisterReceiver(textCommandReceiver) } catch (_: Exception) {}
        try { windowManager.removeView(floatingView) } catch (_: Exception) {}
        speechRecognizer?.destroy()
        executor.shutdown()
        serviceScope.cancel()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
