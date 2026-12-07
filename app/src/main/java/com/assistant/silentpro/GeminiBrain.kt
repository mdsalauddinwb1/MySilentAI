package com.assistant.silentpro

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class GeminiBrain(private val context: Context) {

    private val historyDb = HistoryDatabase(context)

    private fun showToast(msg: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    suspend fun analyzeCommand(userText: String): JSONArray = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("SilentAIPrefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "")?.trim() ?: ""

        if (apiKey.isEmpty()) {
            showToast("API Key ফাঁকা! অ্যাপ ওপেন করে কী সেভ করুন।")
            historyDb.insertRecord(userText, "API Key missing in settings", "FAILED")
            return@withContext JSONArray()
        }

        val recentContext = historyDb.getRecentContext(5)
        val screenContent = if (AgentAccessibilityService.isServiceEnabled()) {
            AgentAccessibilityService.instance?.readCurrentScreenText() ?: "Screen unavailable"
        } else {
            "Accessibility Service is OFF (Screen reading disabled)"
        }

        val urlString = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent"
        val systemPrompt = """
            You are SilentAgent Pro, a deeply integrated Android AI assistant with screen-reading and UI control abilities.
            Convert the user's Bengali or English command into a raw JSON array of sequential actions.
            Return ONLY raw JSON array (no markdown ```json fences, no extra text).

            Supported Action Schemas:
            1. {"type": "open_app", "target": "app_name", "requires_confirm": false}
            2. {"type": "call", "target": "contact_name_or_number", "requires_confirm": true}
            3. {"type": "whatsapp", "target": "contact_name", "message": "text", "requires_confirm": true}
            4. {"type": "sms", "target": "contact_name_or_number", "message": "text", "requires_confirm": true}
            5. {"type": "search", "query": "search_term", "requires_confirm": false}
            6. {"type": "alarm", "hour": 7, "minute": 30, "requires_confirm": false}
            7. {"type": "note", "content": "note_text", "requires_confirm": false}
            8. {"type": "settings", "target": "wifi_or_bluetooth", "requires_confirm": false}
            9. {"type": "ui_click", "target_text": "exact_or_partial_button_text_on_screen", "requires_confirm": false}
            10. {"type": "ui_input", "text": "text_to_type", "hint": "optional_field_hint", "requires_confirm": false}
            11. {"type": "ui_scroll", "direction": "down_or_up", "requires_confirm": false}
            12. {"type": "ui_nav", "command": "back_or_home", "requires_confirm": false}
            13. {"type": "speak_silent", "reply": "concise_bengali_answer_or_screen_summary_max_3_lines", "requires_confirm": false}

            Rules:
            - Use Recent Conversation Context to resolve pronouns like "ওকে" (him/her), "আগেরটা" (previous one).
            - Use Current Screen Content when the user asks to read, summarize, explain, click something on screen, or type into an open app.
            - Set "requires_confirm": true for calls, SMS, WhatsApp messages, or critical actions like payment/delete clicks.
        """.trimIndent()

        val fullPrompt = """
            $systemPrompt

            --- RECENT CONVERSATION CONTEXT ---
            ${if (recentContext.isEmpty()) "None" else recentContext}

            --- CURRENT SCREEN CONTENT ---
            $screenContent

            --- USER VOICE COMMAND ---
            $userText
        """.trimIndent()

        try {
            val url = URL(urlString)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.doOutput = true

            val requestBody = JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", fullPrompt))
                        })
                    })
                })
            }

            OutputStreamWriter(conn.outputStream).use { it.write(requestBody.toString()) }

            val responseCode = conn.responseCode
            if (responseCode != 200) {
                val errBody = conn.errorStream?.bufferedReader()?.readText() ?: "HTTP $responseCode"
                val shortErr = "API Error ($responseCode): ${errBody.take(100)}"
                showToast(shortErr)
                historyDb.insertRecord(userText, shortErr, "FAILED")
                return@withContext JSONArray()
            }

            val responseText = conn.inputStream.bufferedReader().readText()
            val jsonResponse = JSONObject(responseText)
            val rawText = jsonResponse
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .replace("```json", "")
                .replace("```", "")
                .trim()

            return@withContext JSONArray(rawText)
        } catch (e: Exception) {
            val errDetail = "${e.javaClass.simpleName}: ${e.message ?: "No detail"}"
            showToast(errDetail)
            historyDb.insertRecord(userText, errDetail, "FAILED")
            return@withContext JSONArray()
        }
    }
}
