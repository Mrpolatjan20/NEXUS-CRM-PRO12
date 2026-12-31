package uz.nexus.mdm

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class LocalContract(val id: Long, val customer: String, val phone: String, val contract: String,
    val imei: String, val brand: String, val model: String, val amount: String, val months: String, val synced: Boolean)

class ContractDb(context: Context) : SQLiteOpenHelper(context, "nexus_offline.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE contracts (id INTEGER PRIMARY KEY AUTOINCREMENT, customer TEXT NOT NULL, phone TEXT NOT NULL, contract TEXT NOT NULL, imei TEXT NOT NULL, brand TEXT NOT NULL, model TEXT NOT NULL, amount TEXT NOT NULL, months TEXT NOT NULL, synced INTEGER NOT NULL DEFAULT 0)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    fun add(c: LocalContract) {
        val v = ContentValues().apply {
            put("customer", c.customer); put("phone", c.phone); put("contract", c.contract)
            put("imei", c.imei); put("brand", c.brand); put("model", c.model)
            put("amount", c.amount); put("months", c.months); put("synced", 0)
        }
        writableDatabase.insertOrThrow("contracts", null, v)
    }
    fun all(): List<LocalContract> {
        val out = mutableListOf<LocalContract>()
        readableDatabase.rawQuery("SELECT * FROM contracts ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) out += LocalContract(c.getLong(0), c.getString(1), c.getString(2),
                c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                c.getString(8), c.getInt(9) == 1)
        }
        return out
    }
    fun markSynced(id: Long) { writableDatabase.execSQL("UPDATE contracts SET synced=1 WHERE id=?", arrayOf(id.toString())) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("nexus", MODE_PRIVATE)
        val db = ContractDb(this)
        setContent {
            MaterialTheme {
                var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
                var status by remember { mutableStateOf("Offline rejim: shartnomani telefonga saqlash mumkin") }
                var contracts by remember { mutableStateOf(db.all()) }
                var customer by remember { mutableStateOf("") }
                var phone by remember { mutableStateOf("+998") }
                var contractNo by remember { mutableStateOf("") }
                var imei by remember { mutableStateOf("") }
                var brand by remember { mutableStateOf("Samsung") }
                var model by remember { mutableStateOf("") }
                var amount by remember { mutableStateOf("") }
                var months by remember { mutableStateOf("12") }
                var consent by remember { mutableStateOf(false) }
                var loading by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                val client = remember { OkHttpClient() }

                fun syncPending() {
                    scope.launch {
                        if (token.isBlank()) { status = "Sinxronlash uchun API token kiriting"; return@launch }
                        loading = true
                        var sent = 0
                        for (c in contracts.filter { !it.synced }) {
                            try {
                                val payload = JSONObject().apply {
                                    put("imei", c.imei); put("brand", c.brand); put("model", c.model)
                                    put("customer_name", c.customer); put("customer_phone", c.phone)
                                    put("contract_no", c.contract); put("consent_recorded", true)
                                }
                                withContext(Dispatchers.IO) {
                                    val req = Request.Builder().url(BuildConfig.API_BASE + "/devices")
                                        .header("X-Nexus-Token", token)
                                        .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
                                    client.newCall(req).execute().use { response ->
                                        if (!response.isSuccessful) error("HTTP ${response.code}: ${response.body?.string()}")
                                    }
                                }
                                db.markSynced(c.id); sent++
                            } catch (e: Exception) { status = "Sinxronlash to‘xtadi: ${e.message}"; break }
                        }
                        contracts = db.all()
                        if (sent > 0) status = "${sent} ta qurilma yozuvi serverga yuborildi"
                        else if (contracts.none { !it.synced }) status = "Barcha yozuvlar sinxronlangan"
                        loading = false
                    }
                }

                Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("NEXUS MDM", style = MaterialTheme.typography.headlineMedium)
                    Text("Shartnoma kiritish — offline rejim")
                    OutlinedTextField(customer, { customer = it }, label = { Text("Mijoz F.I.Sh.") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(phone, { phone = it }, label = { Text("Telefon") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(contractNo, { contractNo = it }, label = { Text("Shartnoma raqami") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(imei, { imei = it.filter(Char::isDigit).take(15) }, label = { Text("IMEI (15 raqam)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(brand, { brand = it }, label = { Text("Brend") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(model, { model = it }, label = { Text("Model") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(amount, { amount = it.filter(Char::isDigit) }, label = { Text("Umumiy summa (so‘m)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(months, { months = it.filter(Char::isDigit).take(2) }, label = { Text("Muddat (oy)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(consent, { consent = it })
                        Text("Mijoz roziligi olindi")
                    }
                    Button(onClick = {
                        if (customer.trim().length < 2 || phone.length < 7 || contractNo.trim().length < 2 ||
                            imei.length != 15 || brand.trim().length < 2 || model.isBlank() ||
                            amount.toLongOrNull() == null || (months.toIntOrNull() ?: 0) !in 1..60 || !consent) {
                            status = "Maydonlarni tekshiring. IMEI 15 raqam va mijoz roziligi shart."
                        } else {
                            db.add(LocalContract(0, customer.trim(), phone.trim(), contractNo.trim(), imei,
                                brand.trim(), model.trim(), amount, months, false))
                            contracts = db.all()
                            status = "Shartnoma telefonga saqlandi. Internet kelganda sinxronlang."
                            customer = ""; phone = "+998"; contractNo = ""; imei = ""; model = ""; amount = ""; months = "12"; consent = false
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Shartnomani offline saqlash") }
                    OutlinedTextField(token, { token = it }, label = { Text("Server API token") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Button(onClick = { prefs.edit().putString("token", token).apply(); syncPending() },
                        enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                        Text(if (loading) "Sinxronlanmoqda..." else "Serverga sinxronlash")
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    Divider()
                    Text("Saqlangan shartnomalar: ${contracts.size}", style = MaterialTheme.typography.titleMedium)
                    LazyColumn(Modifier.weight(1f)) {
                        items(contracts) { c ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text("${c.customer} • ${c.contract}", style = MaterialTheme.typography.titleSmall)
                                Text("${c.brand} ${c.model} • ${c.amount} so‘m • ${c.months} oy")
                                Text(if (c.synced) "Serverga yuborilgan" else "Offline — yuborilmagan")
                            }
                            Divider()
                        }
                    }
                    Text("Hozircha offline saqlash va qurilma yozuvini sinxronlash MVPsi. To‘liq huquqiy PDF shartnoma, to‘lov jadvali va haqiqiy AI tahlili keyingi bosqichda ulanadi.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
