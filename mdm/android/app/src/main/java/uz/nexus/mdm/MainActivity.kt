package uz.nexus.mdm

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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("nexus", MODE_PRIVATE)
        setContent {
            MaterialTheme {
                var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
                var status by remember { mutableStateOf("Server: " + BuildConfig.API_BASE) }
                var devices by remember { mutableStateOf(listOf<String>()) }
                var loading by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                fun refresh() {
                    scope.launch {
                        loading = true
                        try {
                            val result = withContext(Dispatchers.IO) {
                                val req = Request.Builder().url(BuildConfig.API_BASE + "/devices")
                                    .header("X-Nexus-Token", token).build()
                                OkHttpClient().newCall(req).execute().use { response ->
                                    if (!response.isSuccessful) error("HTTP " + response.code)
                                    JSONArray(response.body?.string() ?: "[]")
                                }
                            }
                            devices = (0 until result.length()).map { i ->
                                val d = result.getJSONObject(i)
                                "${d.optString("customer_name")} • ${d.optString("brand")} ${d.optString("model")} • IMEI ${d.optString("imei")}"
                            }
                            status = "Ulandi: ${devices.size} ta qurilma"
                            prefs.edit().putString("token", token).apply()
                        } catch (e: Exception) { status = "Xatolik: ${e.message}" }
                        loading = false
                    }
                }
                Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("NEXUS MDM", style = MaterialTheme.typography.headlineMedium)
                    Text("Qurilmalarni boshqarish paneli")
                    OutlinedTextField(token, { token = it }, label = { Text("API token") }, modifier = Modifier.fillMaxWidth())
                    Button(onClick = { refresh() }, enabled = !loading && token.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (loading) "Yuklanmoqda..." else "Serverga ulanish")
                    }
                    Text(status)
                    Divider()
                    Text("Ro‘yxatdagi qurilmalar", style = MaterialTheme.typography.titleMedium)
                    LazyColumn { items(devices) { Text(it, Modifier.fillMaxWidth().padding(vertical = 8.dp)) } }
                    Text("Eslatma: bu dastlabki operator paneli. Qurilmani masofadan bloklash funksiyasi yo‘q; u faqat rasmiy OEM/DLC ruxsati bilan qo‘shiladi.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
