package com.example.colabllm

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Msg(val role: String, val text: String)

private val http = OkHttpClient.Builder().readTimeout(0, TimeUnit.SECONDS).build()

/** Streams an OpenAI-compatible chat completion, calling onToken for each delta. */
fun streamChat(baseUrl: String, key: String, history: List<Msg>, onToken: (String) -> Unit) {
    val msgs = JSONArray().apply { history.forEach { put(JSONObject().put("role", it.role).put("content", it.text)) } }
    val body = JSONObject().put("messages", msgs).put("stream", true).toString()
        .toRequestBody("application/json".toMediaType())
    val req = Request.Builder().url(baseUrl.trimEnd('/') + "/v1/chat/completions")
        .header("Authorization", "Bearer $key").post(body).build()
    http.newCall(req).execute().use { r ->
        if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}: ${r.body?.string()?.take(200)}")
        val src = r.body!!.source()
        while (true) {
            val line = src.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val d = line.removePrefix("data:").trim()
            if (d == "[DONE]") break
            val delta = JSONObject(d).getJSONArray("choices").optJSONObject(0)?.optJSONObject("delta")
            delta?.optString("content", "")?.takeIf { it.isNotEmpty() }?.let(onToken)
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        setContent { MaterialTheme { Chat(prefs) } }
    }
}

@Composable
fun Chat(prefs: android.content.SharedPreferences) {
    var url by remember { mutableStateOf(prefs.getString("url", "") ?: "") }
    var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val msgs = remember { mutableStateListOf<Msg>() }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp)) {
        OutlinedTextField(url, { url = it; prefs.edit().putString("url", it).apply() },
            label = { Text("Tunnel URL (https://…trycloudflare.com)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it; prefs.edit().putString("key", it).apply() },
            label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)) {
            items(msgs) { m -> Text("${if (m.role == "user") "You" else "AI"}: ${m.text}", Modifier.padding(vertical = 4.dp)) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), label = { Text("Message") })
            Spacer(Modifier.width(8.dp))
            Button(enabled = !busy && input.isNotBlank() && url.isNotBlank(), onClick = {
                msgs.add(Msg("user", input)); input = ""; error = null; busy = true
                val history = msgs.toList()
                msgs.add(Msg("assistant", ""))
                val idx = msgs.lastIndex
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val sb = StringBuilder()
                            streamChat(url, key, history) { t -> sb.append(t); msgs[idx] = Msg("assistant", sb.toString()) }
                        }
                    } catch (e: Exception) { error = e.message ?: "Request failed" }
                    busy = false
                }
            }) { Text("Send") }
        }
    }
}
