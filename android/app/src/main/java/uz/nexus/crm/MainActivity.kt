package uz.nexus.crm

import android.os.Bundle
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.border
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Calendar

private fun normalizePassportSeries(value: String): String =
    value.uppercase()
        .map { ch ->
            when (ch) {
                'А' -> 'A'
                'В' -> 'B'
                'Е' -> 'E'
                'К' -> 'K'
                'М' -> 'M'
                'Н' -> 'H'
                'О' -> 'O'
                'Р' -> 'P'
                'С' -> 'C'
                'Т' -> 'T'
                'Х' -> 'X'
                'У' -> 'Y'
                else -> ch
            }
        }
        .filter { it in 'A'..'Z' }
        .take(2)
        .joinToString("")

private val darkMode = mutableStateOf(false)
private val Green: Color get() = if (darkMode.value) Color(0xFF8AB4FF) else Color(0xFF08A843)
private val LightGreen: Color get() = if (darkMode.value) Color(0xFF101827) else Color(0xFFF4F4FC)
private val CardSurface: Color get() = if (darkMode.value) Color(0xFF1B2638) else Color.White
private val PrimaryText: Color get() = if (darkMode.value) Color(0xFFE8EEF8) else Color(0xFF10264D)
private val SecondaryText: Color get() = if (darkMode.value) Color(0xFFB7C3D5) else Color(0xFF657594)
private const val API_URL = "https://mrpolatjan-crm-api.onrender.com"

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode.value = getSharedPreferences("nexus_settings", MODE_PRIVATE).getBoolean("dark_mode", false)
        setContent {
            val dark = darkMode.value
            MaterialTheme(
                colorScheme = if (dark) darkColorScheme(
                    primary = Color(0xFF8AB4FF),
                    background = Color(0xFF101827),
                    surface = Color(0xFF1B2638),
                    onSurface = Color(0xFFE8EEF8)
                ) else lightColorScheme(
                    primary = Color(0xFF0754C7),
                    background = Color(0xFFF1F6FF),
                    surface = Color.White,
                    onSurface = Color(0xFF10264D)
                )
            ) { NexusApp() }
        }
    }
}

private suspend fun api(
    method: String,
    path: String,
    token: String? = null,
    body: JSONObject? = null
): String = withContext(Dispatchers.IO) {
    val c = URL(API_URL + path).openConnection() as HttpURLConnection
    try {
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/json")
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val detail = try { JSONObject(response).optString("detail", "Server xatosi: " + code) }
            catch (_: Exception) { "Server xatosi: " + code }
            throw Exception(detail)
        }
        response
    } finally { c.disconnect() }
}

private fun JSONObject.text(key: String): String {
    val v = optString(key, "")
    return if (v == "null") "" else v
}

data class Session(
    val token: String,
    val username: String,
    val fullName: String,
    val role: String
)

internal fun secureSessionPrefs(context: Context): android.content.SharedPreferences {
    val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()
    return EncryptedSharedPreferences.create(
        context,
        "nexus_secure_session",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
}

@Composable
fun NexusApp() {
    val context = LocalContext.current
    var session by remember { mutableStateOf<Session?>(null) }
    var splash by remember { mutableStateOf(true) }
    var restoring by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        try {
            val prefs = secureSessionPrefs(context)
            val savedToken = prefs.getString("access_token", null)
            if (!savedToken.isNullOrBlank()) {
                try {
                    val me = JSONObject(api("GET", "/me", savedToken))
                    session = Session(savedToken, me.text("username"), me.text("full_name"), me.text("role"))
                } catch (e: Exception) {
                    // Keep the encrypted token if the network is temporarily unavailable.
                    // A rejected/expired token is removed; user can sign in again.
                    if ((e.message ?: "").contains("401") || (e.message ?: "").contains("403")) {
                        prefs.edit().remove("access_token").apply()
                    }
                }
            }
        } catch (_: Exception) {
            // Encryption/key recovery issues must not crash the app or expose credentials.
        } finally {
            restoring = false
        }
        kotlinx.coroutines.delay(500)
        splash = false
    }

    if (splash || restoring) {
        Box(Modifier.fillMaxSize().background(Green), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Mrpolatjan CRM", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(20.dp))
                CircularProgressIndicator(color = Color.White)
            }
        }
    } else if (session == null) {
        LoginScreen(
            onLogin = { loggedIn, rememberMe ->
                try {
                    val editor = secureSessionPrefs(context).edit()
                    if (rememberMe) editor.putString("access_token", loggedIn.token)
                    else editor.remove("access_token")
                    editor.apply()
                } catch (_: Exception) {
                    Toast.makeText(context, "Sessiyani xavfsiz saqlab bo‘lmadi", Toast.LENGTH_SHORT).show()
                }
                session = loggedIn
            }
        )
    } else {
        MainDashboard(session!!, logout = {
            try { secureSessionPrefs(context).edit().remove("access_token").apply() } catch (_: Exception) {}
            session = null
        })
    }
}

@Composable
fun LoginScreen(onLogin: (Session, Boolean) -> Unit) {
    val context = LocalContext.current
    val credentialPrefs = remember { secureSessionPrefs(context) }
    var username by remember { mutableStateOf(credentialPrefs.getString("saved_username", "") ?: "") }
    var password by remember { mutableStateOf(credentialPrefs.getString("saved_password", "") ?: "") }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var hasSavedLogin by remember { mutableStateOf(false) }
    var rememberMe by remember { mutableStateOf(!credentialPrefs.getString("saved_username", "").isNullOrBlank()) }
    var hasFaceTemplate by remember { mutableStateOf(FaceTemplateStore.exists(context)) }
    var showFaceCamera by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val faceCameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showFaceCamera = true
        else error = "Yuz orqali kirish uchun kameraga ruxsat bering."
    }

    LaunchedEffect(Unit) {
        hasSavedLogin = try {
            !credentialPrefs.getString("saved_username", null).isNullOrBlank() ||
                !secureSessionPrefs(context).getString("access_token", null).isNullOrBlank()
        } catch (_: Exception) { false }
    }

    Surface(Modifier.fillMaxSize(), color = LightGreen) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = maxHeight)
                    .verticalScroll(rememberScrollState()).imePadding()
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Box(Modifier.size(76.dp).background(Green, RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                        Text("M", color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Mrpolatjan", color = PrimaryText, fontSize = 31.sp, fontWeight = FontWeight.ExtraBold)
                        Text("CRM", color = Green, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.height(20.dp)) {
                            listOf(8, 12, 16, 20).forEach { h ->
                                Spacer(Modifier.width(7.dp).height(h.dp).background(Green, RoundedCornerShape(3.dp)))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("CRM – Boshqaruv tizimi", color = SecondaryText, fontSize = 15.sp)
                Spacer(Modifier.height(28.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = CardSurface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 5.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text("Tizimga kirish", color = PrimaryText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("Login-parol yoki yuz orqali kiring", color = SecondaryText, fontSize = 12.sp)
                        Spacer(Modifier.height(20.dp))
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it; error = "" },
                            label = { Text("Login") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it; error = "" },
                            label = { Text("Parol") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = rememberMe, onCheckedChange = { rememberMe = it })
                            Text("Meni eslab qol", color = PrimaryText, fontSize = 14.sp)
                        }
                        if (error.isNotBlank()) {
                            Text(error, color = Color.Red, modifier = Modifier.padding(top = 10.dp), fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                if (username.isBlank() || password.isBlank()) error = "Login va parolni kiriting"
                                else {
                                    loading = true
                                    scope.launch {
                                        try {
                                            val response = JSONObject(api("POST", "/auth/login", body = JSONObject().put("username", username.trim()).put("password", password)))
                                            val token = response.getString("access_token")
                                            val me = JSONObject(api("GET", "/me", token))
                                            if (rememberMe) {
                                                credentialPrefs.edit()
                                                    .putString("saved_username", username.trim())
                                                    .putString("saved_password", password)
                                                    .apply()
                                            } else {
                                                credentialPrefs.edit().remove("saved_username").remove("saved_password").apply()
                                            }
                                            onLogin(Session(token, me.text("username"), me.text("full_name"), me.text("role")), rememberMe)
                                        } catch (e: Exception) {
                                            error = e.message ?: "Ulanish xatosi"
                                        } finally { loading = false }
                                    }
                                }
                            },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth().padding(top = 18.dp).height(54.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Green)
                        ) {
                            if (loading) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White)
                            else Text("LOGIN VA PAROL BILAN KIRISH", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = {
                                val savedToken = try {
                                    secureSessionPrefs(context).getString("access_token", null)
                                } catch (_: Exception) { null }
                                if (savedToken.isNullOrBlank()) {
                                    error = "Avval login va parol bilan bir marta kiring."
                                } else if (!FaceTemplateStore.exists(context)) {
                                    hasFaceTemplate = false
                                    error = "Avval menyudan yuzingizni ro‘yxatdan o‘tkazing."
                                } else if (androidx.core.content.ContextCompat.checkSelfPermission(
                                        context, android.Manifest.permission.CAMERA
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                ) {
                                    error = ""
                                    showFaceCamera = true
                                } else {
                                    faceCameraPermission.launch(android.Manifest.permission.CAMERA)
                                }
                            },
                            enabled = !loading && hasSavedLogin && hasFaceTemplate,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(52.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF153B70))
                        ) {
                            Text("◉  KAMERA ORQALI YUZ BILAN KIRISH", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                        if (!hasSavedLogin) {
                            Text("Yuz orqali kirish birinchi login-parol kirishidan keyin faollashadi.", color = SecondaryText, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
                Text("Xavfsiz. Tez. Ishonchli.", color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("© 2026 Mrpolatjan CRM", color = SecondaryText, fontSize = 11.sp)
            }
        }
    }
    if (showFaceCamera) {
        Dialog(
            onDismissRequest = { if (!loading) showFaceCamera = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            CameraCaptureScreen(
                requireLiveness = true,
                onClose = { if (!loading) showFaceCamera = false },
                onCaptured = { bitmap ->
                    showFaceCamera = false
                    scope.launch {
                        loading = true
                        var croppedFace: Bitmap? = null
                        try {
                            val savedToken = secureSessionPrefs(context).getString("access_token", null)
                                ?: throw Exception("Saqlangan sessiya topilmadi. Login-parol bilan kiring.")
                            val savedEmbedding = FaceTemplateStore.read(context)
                                ?: throw Exception("Yuz shabloni topilmadi. Qayta ro‘yxatdan o‘tkazing.")
                            croppedFace = FaceImageProcessor.detectAndCrop(context, bitmap)
                            val currentEmbedding = withContext(Dispatchers.Default) {
                                FaceRecognitionEngine.create(context).use { it.createEmbedding(croppedFace!!) }
                            }
                            val similarity = FaceRecognitionEngine.create(context).use {
                                it.cosineSimilarity(savedEmbedding, currentEmbedding)
                            }
                            // Experimental threshold; must be calibrated on real devices before production use.
                            if (similarity < 0.72f) {
                                throw Exception("Yuz mos kelmadi. Yaxshiroq yorug‘likda qayta urinib ko‘ring yoki login-parol bilan kiring.")
                            }
                            val me = JSONObject(api("GET", "/me", savedToken))
                            onLogin(Session(savedToken, me.text("username"), me.text("full_name"), me.text("role")), rememberMe)
                        } catch (e: Exception) {
                            error = e.message ?: "Yuz orqali kirishda xatolik."
                        } finally {
                            croppedFace?.recycle()
                            bitmap.recycle()
                            loading = false
                        }
                    }
                }
            )
        }
    }
}

@Composable
fun MainDashboard(session: Session, logout: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf("home") }
    var faceMessage by remember { mutableStateOf("") }
    var drawerOpen by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var selectedContractCode by remember { mutableStateOf("") }
    var selectedStockAmount by remember { mutableStateOf("") }
    var selectedCustomerForContract by remember { mutableStateOf<JSONObject?>(null) }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    fun navigate(target: String) {
        if (target == "workflow") selectedCustomerForContract = null
        page = target
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.fillMaxHeight().width(310.dp),
                drawerContainerColor = CardSurface
            ) {
                Column(Modifier.fillMaxWidth().background(Color(0xFFE8F8EE)).padding(horizontal = 18.dp, vertical = 28.dp)) {
                    Box(
                        Modifier.align(Alignment.CenterHorizontally).size(88.dp)
                            .background(Color.White, androidx.compose.foundation.shape.CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("◎", color = Color(0xFF08B84A), fontSize = 52.sp)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(session.fullName.ifBlank { session.username }, color = Color(0xFF111111), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Text(session.role.uppercase(), color = Color(0xFF555555), fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(10.dp))
                    Text("Mrpolatjan CRM", color = Color(0xFF078D3B), fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Spacer(Modifier.height(12.dp))
                @Composable
                fun drawerItem(icon: String, title: String, target: String) {
                    NavigationDrawerItem(
                        icon = { Text(icon, fontSize = 20.sp) },
                        label = { Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                        selected = page == target,
                        onClick = { navigate(target) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = Color(0xFFE2F7E9),
                            selectedIconColor = Color(0xFF08A843),
                            selectedTextColor = Color(0xFF087B36),
                            unselectedTextColor = PrimaryText
                        )
                    )
                }
                drawerItem("◉", "Mijozlar", "customers")
                drawerItem("▣", "Shartnomalar", "contracts")
                drawerItem("◇", "Chiqim tovar", "stock")
                drawerItem("▤", "Fakturalar", "invoices")
                drawerItem("▤", "So‘rovnoma", "workflow")
                drawerItem("▥", "Mijoz tahlili va hisobotlar", "reports")
                if (session.role == "admin") {
                    drawerItem("♙", "Xodimlar", "employees")
                    drawerItem("▣", "Ta’minotchilar", "suppliers")
                    drawerItem("◷", "Faoliyat tarixi", "audit")
                }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), color = Color(0xFFE5E5E5))
                drawerItem("☼", "Yuz orqali kirishni sozlash", "face_settings")
                drawerItem("⚙", "Sozlamalar", "settings")
                drawerItem("⇩", "Ilovani yangilash", "updates")
                Spacer(Modifier.weight(1f))
                NavigationDrawerItem(
                    icon = { Text("⇥", color = Color(0xFFD9534F), fontSize = 20.sp) },
                    label = { Text("Akkauntdan chiqish", color = Color(0xFFD9534F), fontWeight = FontWeight.SemiBold) },
                    selected = false,
                    onClick = { scope.launch { drawerState.close() }; logout() },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                )
                Text("Dastur versiyasi: 2.0.3", color = SecondaryText, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    ) {
        Column(Modifier.fillMaxSize().background(LightGreen).statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(62.dp).background(CardSurface).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("☰", color = Color(0xFF111111), fontSize = 27.sp, modifier = Modifier.clickable { scope.launch { drawerState.open() } }.padding(7.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val sectionTitle = when (page) {
                        "contracts" -> "Shartnomalar"
                        "stock" -> "Chiqim tovarlar"
                        "invoices" -> "Fakturalar"
                        "suppliers" -> "Ta’minotchilar"
                        "customers" -> "Mijozlar"
                        "search" -> "Mijoz qidirish"
                        "workflow" -> "So‘rovnoma"
                        "home" -> "Bosh sahifa"
                        else -> "Mrpolatjan CRM"
                    }
                    Text(sectionTitle, color = if (page == "home") Color(0xFF08A843) else Color(0xFF111111), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    if (page in listOf("contracts", "stock", "invoices")) "▽" else "⌕",
                    color = Color(0xFF111111), fontSize = 27.sp,
                    modifier = Modifier.clickable { if (page !in listOf("contracts", "stock", "invoices")) page = "search" }.padding(horizontal = 7.dp)
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (page) {
                    "home" -> CRMHomeLanding(
                        onSearch = { page = "search" },
                        onCreate = { selectedCustomerForContract = null; page = "workflow" },
                        onHelp = { showHelp = true }
                    )
                    "updates" -> UpdatePage { page = "home" }
                    "settings" -> SettingsPage(
                        dark = darkMode.value,
                        onDarkChange = {
                            darkMode.value = it
                            context.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)
                                .edit().putBoolean("dark_mode", it).apply()
                        },
                        back = { page = "home" }
                    )
                    "workflow" -> SorovnomaPage(
                        session = session,
                        existingCustomer = selectedCustomerForContract,
                        back = { selectedCustomerForContract = null; page = "home" }
                    )
                    "face_settings" -> FaceLoginSettingsPage(message = faceMessage, back = { page = "home" })
                    else -> ApiPage(
                        session = session,
                        page = page,
                        back = { page = "home" },
                        selectedContractCode = selectedContractCode,
                        onOpenStock = { code -> selectedContractCode = code; page = "stock" },
                        onOpenInvoice = { code, amount -> selectedContractCode = code; selectedStockAmount = amount; page = "invoices" },
                        selectedStockAmount = selectedStockAmount,
                        onContractCreated = { code -> selectedContractCode = code; page = "contracts" },
                        onStartWorkflow = { page = "workflow"; selectedCustomerForContract = null },
                        onUseCustomerForContract = { customer -> selectedCustomerForContract = customer; page = "workflow" },
                        onOpenFinanceApplications = { page = "applications" }
                    )
                }
            }

            Surface(color = CardSurface, shadowElevation = 8.dp) {
                Row(
                    Modifier.fillMaxWidth().height(76.dp).padding(horizontal = 4.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BottomCrmTab("♙", "Mijozlar", page in listOf("home", "customers", "search")) { page = "customers" }
                    BottomCrmTab("▣", "Shartnomalar", page == "contracts") { page = "contracts" }
                    BottomCrmTab("◇", "Chiqim tovar", page == "stock") { page = "stock" }
                    BottomCrmTab("▤", "Fakturalar", page == "invoices") { page = "invoices" }
                }
            }
        }
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Yordam") },
            text = { Text("Tizimdan foydalanish bo‘yicha yordam uchun administratorga murojaat qiling.") },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Yopish") } }
        )
    }
}

@Composable
private fun BottomCrmTab(icon: String, label: String, selected: Boolean, onClick: () -> Unit) {
    val active = Color(0xFF08A843)
    Column(
        Modifier.widthIn(min = 72.dp).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(width = 82.dp, height = 38.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(if (selected) Color(0xFFE1F7E9) else Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            Text(icon, color = if (selected) active else Color(0xFF999999), fontSize = 25.sp)
        }
        Text(label, color = if (selected) active else Color(0xFF999999), fontSize = 10.sp, maxLines = 1, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun CRMHomeLanding(onSearch: () -> Unit, onCreate: () -> Unit, onHelp: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = if (darkMode.value) Color(0xFF20334A) else Color(0xFF087D3B))
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("MRPOLATJAN CRM", color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("Savdo va mijozlar boshqaruvi", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text("Mijozni toping yoki yangi muddatli to‘lov arizasini boshlang.", color = Color.White.copy(alpha = 0.88f), fontSize = 13.sp, lineHeight = 19.sp)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Button(onClick = onSearch, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF087D3B))) {
                        Text("Mijozni qidirish", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onCreate, border = androidx.compose.foundation.BorderStroke(1.dp, Color.White), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) {
                        Text("+ Yangi ariza")
                    }
                }
            }
        }
        Text("TEZKOR AMALLAR", color = SecondaryText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Card(Modifier.weight(1f).clickable(onClick = onSearch), colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("⌕", color = Green, fontSize = 30.sp)
                    Text("Mijozni topish", color = PrimaryText, fontWeight = FontWeight.Bold)
                    Text("Telefon raqami orqali", color = SecondaryText, fontSize = 11.sp)
                }
            }
            Card(Modifier.weight(1f).clickable(onClick = onCreate), colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("＋", color = Green, fontSize = 30.sp)
                    Text("Yangi so‘rovnoma", color = PrimaryText, fontWeight = FontWeight.Bold)
                    Text("Bosqichma-bosqich rasmiylashtirish", color = SecondaryText, fontSize = 11.sp)
                }
            }
        }
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("ISH JARAYONI", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                val steps = listOf("01" to "Mijoz anketasi", "02" to "Skoring va moliyalashtirish", "03" to "Shartnoma va imzo", "04" to "Chiqim va faktura")
                steps.forEachIndexed { index, step ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Green.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                            Text(step.first, color = Green, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(step.second, color = PrimaryText, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 11.dp))
                        if (index < steps.lastIndex) Text("›", color = SecondaryText, fontSize = 20.sp)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onHelp) { Text("Yordam va qo‘llanma") }
        }
    }
}

@Composable
fun FaceLoginSettingsPage(
    message: String,
    back: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCamera by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(message) }
    var enrolled by remember { mutableStateOf(FaceTemplateStore.exists(context)) }

    Column(        Modifier.fillMaxSize().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("‹ Orqaga", color = Green, fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable { back() }.padding(8.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Kamera orqali yuzni ro‘yxatdan o‘tkazish", color = Green,
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Yuz tasviri telefonda qayta ishlanadi. Xom surat saqlanmaydi; yuz shabloni telefonning himoyalangan xotirasida saqlanadi.",
                    color = PrimaryText, fontSize = 13.sp
                )
                Text(
                    if (enrolled) "Holat: yuz shabloni saqlangan" else "Holat: yuz hali ro‘yxatdan o‘tmagan",
                    color = if (enrolled) Green else SecondaryText,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = { status = ""; showCamera = true },
                    enabled = !processing,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Green)
                ) {
                    Text(if (enrolled) "YUZNI QAYTA RO‘YXATDAN O‘TKAZISH" else "YUZIMNI RO‘YXATDAN O‘TKAZISH")
                }
                OutlinedButton(
                    onClick = {
                        FaceTemplateStore.clear(context)
                        enrolled = false
                        status = "Yuz shabloni o‘chirildi."
                    },
                    enabled = enrolled && !processing,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("YUZ SHABLONINI O‘CHIRISH") }
                if (processing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = Green)
                        Text("Yuz tekshirilmoqda…", color = SecondaryText)
                    }
                }
                if (status.isNotBlank()) Text(status, color = Green, fontSize = 13.sp)
                Text(
                    "Eslatma: kirishda kamera ko‘z yumib-ochish va boshni burish harakatlarini tekshiradi. Bu oddiy suratni qaytarishga qarshi qo‘shimcha tekshiruv, ammo professional anti-spoof himoyasi emas.",
                    color = SecondaryText, fontSize = 11.sp
                )
            }
        }
    }

    if (showCamera) {
        Dialog(
            onDismissRequest = { if (!processing) showCamera = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            CameraCaptureScreen(
                onClose = { if (!processing) showCamera = false },
                onCaptured = { bitmap ->
                    showCamera = false
                    scope.launch {
                        processing = true
                        try {
                            val face = FaceImageProcessor.detectAndCrop(context, bitmap)
                            val embedding = withContext(Dispatchers.Default) {
                                FaceRecognitionEngine.create(context).use { it.createEmbedding(face) }
                            }
                            FaceTemplateStore.save(context, embedding)
                            enrolled = true
                            status = "Yuzingiz muvaffaqiyatli ro‘yxatdan o‘tdi."
                        } catch (e: Exception) {
                            status = e.message ?: "Yuzni ro‘yxatdan o‘tkazishda xatolik."
                        } finally {
                            processing = false
                            bitmap.recycle()
                        }
                    }
                }
            )
        }
    }
}

@Composable
fun SettingsPage(dark: Boolean, onDarkChange: (Boolean) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Orqaga", color = Green, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { back() }.padding(8.dp))
            Text("Sozlamalar", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Card(colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Tashqi ko‘rinish", color = PrimaryText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("Ilova rang rejimini tanlang", color = SecondaryText, fontSize = 13.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onDarkChange(false) }, modifier = Modifier.weight(1f)) {
                        Text("☀ Kunduzgi")
                    }
                    Button(onClick = { onDarkChange(true) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                        Text("☾ Qorong‘i")
                    }
                }
                Text(if (dark) "Hozir qorong‘i rejim yoqilgan." else "Hozir kunduzgi rejim yoqilgan.",
                    color = SecondaryText, fontSize = 12.sp)
            }
        }
    }
}


@Composable
fun UpdatePage(back: () -> Unit) {
    val context = LocalContext.current
    var checking by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var latestVersion by remember { mutableStateOf("") }
    var downloadUrl by remember { mutableStateOf("") }
    var currentVersion by remember { mutableStateOf("—") }
    var downloadId by remember { mutableStateOf<Long?>(null) }
    var downloadReady by remember { mutableStateOf(false) }
    var downloadFailed by remember { mutableStateOf(false) }
    var downloadStatus by remember { mutableStateOf("") }

    fun versionParts(value: String): List<Int> =
        value.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }

    fun isNewer(remote: String, local: String): Boolean {
        val a = versionParts(remote)
        val b = versionParts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    LaunchedEffect(Unit) {
        try {
            currentVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "—"
            val release = withContext(Dispatchers.IO) {
                val connection = URL("https://api.github.com/repos/Mrpolatjan20/NEXUS-CRM-PRO12/releases/latest").openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 15000
                    connection.readTimeout = 20000
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    connection.setRequestProperty("User-Agent", "Mrpolatjan-CRM-Android")
                    if (connection.responseCode !in 200..299) throw Exception("GitHub Release tekshiruvida xatolik: HTTP " + connection.responseCode)
                    JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                } finally { connection.disconnect() }
            }
            latestVersion = release.optString("tag_name", "").removePrefix("v")
            val assets = release.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name") == "Mrpolatjan-CRM.apk") {
                    downloadUrl = asset.optString("browser_download_url", "")
                    break
                }
            }
            if (latestVersion.isBlank()) error = "GitHub’da hali Release yaratilmagan."
            else if (downloadUrl.isBlank()) error = "Release topildi, lekin Mrpolatjan-CRM.apk fayli yo‘q."
        } catch (e: Exception) {
            error = e.message ?: "Yangilanishni tekshirishda xatolik."
        } finally {
            checking = false
        }
    }

    LaunchedEffect(downloadId) {
        val id = downloadId ?: return@LaunchedEffect
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        while (!downloadReady && !downloadFailed) {
            val cursor = manager.query(DownloadManager.Query().setFilterById(id))
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            downloadReady = true
                            downloadStatus = "APK muvaffaqiyatli yuklandi."
                        }
                        DownloadManager.STATUS_FAILED -> {
                            downloadFailed = true
                            val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            error = "APK yuklanmadi. Xato kodi: $reason"
                        }
                        DownloadManager.STATUS_RUNNING -> downloadStatus = "APK yuklanmoqda…"
                        DownloadManager.STATUS_PENDING -> downloadStatus = "Yuklab olish navbatda…"
                        DownloadManager.STATUS_PAUSED -> downloadStatus = "Yuklab olish vaqtincha to‘xtadi…"
                    }
                } else {
                    downloadFailed = true
                    error = "Yuklab olish vazifasi topilmadi. Qayta urinib ko‘ring."
                }
            } finally { cursor?.close() }
            if (!downloadReady && !downloadFailed) kotlinx.coroutines.delay(900)
        }
    }

    fun installDownloadedApk() {
        val id = downloadId ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.packageName)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                error = "Ruxsatni yoqing, ilovaga qayting va O‘RNATISH tugmasini yana bosing."
                return
            }
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val apkUri = manager.getUriForDownloadedFile(id)
                ?: throw Exception("Yuklangan APK manzili topilmadi. Qayta yuklab oling.")
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            error = ""
        } catch (e: Exception) {
            error = e.message ?: "Android o‘rnatish oynasini ochib bo‘lmadi."
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Orqaga", color = Green, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { back() }.padding(8.dp))
            Text("Ilovani yangilash", color = Green, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        Card(colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("MRPOLATJAN CRM", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("O‘rnatilgan versiya: $currentVersion", color = PrimaryText)
                if (checking) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = Green)
                        Spacer(Modifier.width(10.dp))
                        Text("Yangilanish tekshirilmoqda…", color = PrimaryText)
                    }
                } else if (latestVersion.isNotBlank() && downloadUrl.isNotBlank()) {
                    Text("Oxirgi versiya: $latestVersion", color = PrimaryText)
                    if (isNewer(latestVersion, currentVersion)) {
                        Text("Yangi versiya mavjud.", color = Green, fontWeight = FontWeight.SemiBold)
                        if (downloadId == null || downloadFailed) {
                            Button(
                                onClick = {
                                    try {
                                        error = ""
                                        downloadReady = false
                                        downloadFailed = false
                                        downloadStatus = "Yuklab olish boshlanmoqda…"
                                        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                                        val request = DownloadManager.Request(Uri.parse(downloadUrl))
                                            .setTitle("Mrpolatjan CRM v$latestVersion")
                                            .setDescription("Ilova yangilanishi yuklab olinmoqda")
                                            .setMimeType("application/vnd.android.package-archive")
                                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                            .setAllowedOverMetered(true)
                                            .setAllowedOverRoaming(false)
                                            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "Mrpolatjan-CRM-$latestVersion.apk")
                                        downloadId = manager.enqueue(request)
                                    } catch (e: Exception) {
                                        error = e.message ?: "Yuklab olish boshlanmadi."
                                        downloadFailed = true
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Green),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("YANGILANISHNI YUKLAB OLISH") }
                        } else if (downloadReady) {
                            Text("✓ APK yuklab olindi", color = Green, fontWeight = FontWeight.Bold)
                            Button(onClick = { installDownloadedApk() }, colors = ButtonDefaults.buttonColors(containerColor = Green), modifier = Modifier.fillMaxWidth()) {
                                Text("O‘RNATISHNI BOSHLASH")
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(20.dp), color = Green)
                                Spacer(Modifier.width(10.dp))
                                Text(downloadStatus, color = PrimaryText)
                            }
                        }
                        Text("O‘rnatish vaqtida Android ruxsat so‘rashi mumkin. Ruxsatni yoqib, ilovaga qayting va o‘rnatishni davom ettiring. Ma’lumotlaringiz saqlanadi.", color = SecondaryText, fontSize = 12.sp)
                    } else {
                        Text("✓ Ilova eng so‘nggi versiyada.", color = Green, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (error.isNotBlank()) Text(error, color = Color(0xFFB3261E), fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun HomePage(open: (String) -> Unit) {
    val menu = listOf(
        "workflow" to "So‘rovnoma",
        "applications" to "Moliyalashtirish arizalari",
        "employees" to "Xodimlar",
        "reports" to "Hisobotlar",
        "audit" to "Faoliyat tarixi",
        "updates" to "Ilovani yangilash"
    )
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("Bosh sahifa", color = Green, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text("Mijoz va savdo jarayonlarini boshqarish", color = Color.Gray)
        Spacer(Modifier.height(18.dp))
        menu.forEach { item ->
            Card(
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable { open(item.first) },
                colors = CardDefaults.cardColors(containerColor = CardSurface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (item.first) {
                            "workflow" -> "📝"
                            "applications" -> "📋"
                            "employees" -> "👨‍💼"
                            "reports" -> "📊"
                            "updates" -> "⬇️"
                            else -> "🕘"
                        },
                        fontSize = 25.sp
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(item.second, Modifier.weight(1f), color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("›", color = Green, fontSize = 26.sp)
                }
            }
        }
    }
}

@Composable
fun SorovnomaPage(session: Session, back: () -> Unit, existingCustomer: JSONObject? = null) {
    val scope = rememberCoroutineScope()
    var stage by remember(existingCustomer?.optInt("id") ?: 0) { mutableIntStateOf(if ((existingCustomer?.optInt("id") ?: 0) > 0) 1 else 0) }
    var fullName by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("full_name") ?: "") }
    var phone by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("phone") ?: "") }
    var address by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("address") ?: "") }
    var passportSeries by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("passport_number")?.take(2) ?: "") }
    var passportNumber by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("passport_number")?.drop(2) ?: "") }
    var birthDate by remember(existingCustomer?.optInt("id") ?: 0) {
        mutableStateOf(existingCustomer?.text("birth_date")?.takeIf { it.length == 10 }?.let { it.substring(8,10)+"."+it.substring(5,7)+"."+it.substring(0,4) } ?: "")
    }
    var passportSeriesMenu by remember { mutableStateOf(false) }
    var pinfl by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("pinfl") ?: "") }
    var incomeType by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("income_type") ?: "") }
    var incomeSource by remember(existingCustomer?.optInt("id") ?: 0) { mutableStateOf(existingCustomer?.text("income_source") ?: "") }
    var customerId by remember(existingCustomer?.optInt("id") ?: 0) { mutableIntStateOf(existingCustomer?.optInt("id") ?: 0) }
    var contractCode by remember { mutableStateOf("") }
    var deviceImei by remember { mutableStateOf("") }
    var deviceBrand by remember { mutableStateOf("") }
    var deviceModel by remember { mutableStateOf("") }
    var deviceConsent by remember { mutableStateOf(false) }
    var imeiScanBusy by remember { mutableStateOf(false) }
    var imeiScanMessage by remember { mutableStateOf("") }
    var showImeiCamera by remember { mutableStateOf(false) }
    val imeiContext = LocalContext.current
    val imeiCameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) showImeiCamera = true
        else imeiScanMessage = "IMEI ni suratga olish uchun kameraga ruxsat bering."
    }
    fun processImeiPhoto(bitmap: Bitmap) {
        imeiScanBusy = true
        imeiScanMessage = "IMEI aniqlanmoqda…"
        try {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    val digits = result.text.replace(Regex("[^0-9]"), "")
                    val candidates = Regex("\\d{15}").findAll(digits).map { it.value }.toList()
                    if (candidates.isNotEmpty()) {
                        deviceImei = candidates.first()
                        imeiScanMessage = if (candidates.size > 1) "Birinchi IMEI topildi. Ikkinchi SIM IMEI bo‘lsa, tekshirib oling." else "IMEI aniqlandi. Raqamni tekshirib tasdiqlang."
                    } else imeiScanMessage = "15 xonali IMEI topilmadi. Yorliqni yaqinroq va tiniq rasmga oling."
                }
                .addOnFailureListener { imeiScanMessage = "Rasmdan IMEI o‘qilmadi. Qayta urinib ko‘ring." }
                .addOnCompleteListener { imeiScanBusy = false; if (!bitmap.isRecycled) bitmap.recycle(); recognizer.close() }
        } catch (e: Exception) {
            imeiScanBusy = false
            if (!bitmap.isRecycled) bitmap.recycle()
            imeiScanMessage = "Rasmni qayta ishlashda xato. Yana urinib ko‘ring."
            android.util.Log.e("MrpolatjanCRM", "IMEI OCR failed", e)
        }
    }
    if (showImeiCamera) {
        Dialog(onDismissRequest = { showImeiCamera = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            CameraCaptureScreen(requireLiveness = false, useFrontCamera = false, onClose = { showImeiCamera = false }, onCaptured = { bitmap -> showImeiCamera = false; processImeiPhoto(bitmap) })
        }
    }
    var productName by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Smartfonlar") }
    var supplier by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf("1") }
    var supplierRows by remember { mutableStateOf(JSONArray()) }
    var catalogRows by remember { mutableStateOf(JSONArray()) }
    var catalogCategories by remember { mutableStateOf(listOf("Smartfonlar", "Maishiy texnikalar", "Qurilish mahsulotlari", "Qurilish uskunalari")) }
    var supplierMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var modelQuery by remember { mutableStateOf("") }
    var term by remember { mutableIntStateOf(12) }
    var paymentDay by remember { mutableStateOf("1") }
    var guarantorName by remember { mutableStateOf("") }
    var guarantorPhone by remember { mutableStateOf("") }
    var guarantorPassport by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var contractTab by remember { mutableStateOf("Tovarlar") }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    LaunchedEffect(session.token) {
        try { supplierRows = JSONArray(api("GET", "/suppliers", session.token)) } catch (_: Exception) { supplierRows = JSONArray() }
        try {
            val catalogResponse = JSONObject(api("GET", "/catalog", session.token))
            catalogRows = catalogResponse.optJSONArray("items") ?: JSONArray()
            val serverCategories = catalogResponse.optJSONArray("categories")
            val loadedCategories = mutableListOf<String>()
            if (serverCategories != null) {
                for (i in 0 until serverCategories.length()) {
                    val name = serverCategories.optString(i).trim()
                    if (name.isNotBlank() && loadedCategories.none { it.equals(name, ignoreCase = true) }) loadedCategories.add(name)
                }
            }
            if (loadedCategories.isEmpty()) {
                for (i in 0 until catalogRows.length()) {
                    val name = catalogRows.optJSONObject(i)?.optString("category")?.trim().orEmpty()
                    if (name.isNotBlank() && loadedCategories.none { it.equals(name, ignoreCase = true) }) loadedCategories.add(name)
                }
            }
            if (loadedCategories.isNotEmpty()) catalogCategories = loadedCategories
        } catch (_: Exception) { catalogRows = JSONArray() }
    }
    val incomeOptions = listOf("formal" to "Rasmiy", "budget" to "Byudjet", "pensioner" to "Pensioner", "informal" to "Norasmiy daromad egasi")
    val creditLimit = when (incomeType) { "budget" -> 25000000; "formal" -> 15000000; "pensioner" -> 10000000; else -> 4000000 }
    val markup = when (term) { 3 -> 26; 6 -> 35; else -> if (incomeType == "informal") 50 else 42 }
    val base = (price.toDoubleOrNull() ?: 0.0) * (quantity.toIntOrNull() ?: 0)
    val total = base * (1 + markup / 100.0)
    val money: (Double) -> String = { String.format("%,.0f", it) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Orqaga", color = Green, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { back() }.padding(8.dp))
            Column(Modifier.weight(1f)) { Text("Mijoz anketasi", color = Green, fontSize = 21.sp, fontWeight = FontWeight.Bold); Text("Bosqich " + (stage + 1) + " / 3", color = SecondaryText, fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Mijoz", "Shartnoma", "Yakun").forEachIndexed { index, label ->
                Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (stage == index) Green else CardSurface).clickable(enabled = index <= stage && !busy) { stage = index }.padding(vertical = 11.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = if (stage == index) Color.White else SecondaryText, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
        if (stage == 0) {
            Card(colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("MIJOZ MA’LUMOTLARI", color = Green, fontWeight = FontWeight.Bold)
                    OutlinedTextField(fullName, { fullName = it }, label = { Text("F.I.Sh.") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Box(Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { passportSeriesMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (passportSeries.isBlank()) "Pasport seriyasini tanlang" else "Pasport seriyasi: $passportSeries")
                        }
                        DropdownMenu(expanded = passportSeriesMenu, onDismissRequest = { passportSeriesMenu = false }) {
                            listOf("AD", "AB", "AC", "AE", "AF").forEach { option ->
                                DropdownMenuItem(text = { Text(option) }, onClick = { passportSeries = option; passportSeriesMenu = false })
                            }
                        }
                    }
                    OutlinedTextField(passportNumber, { passportNumber = it.filter(Char::isDigit).take(7) }, label = { Text("Pasport raqami (7 raqam)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(birthDate, { birthDate = it.filter { ch -> ch.isDigit() || ch == '.' }.take(10) }, label = { Text("Tug‘ilgan sana (KK.OO.YYYY)") }, placeholder = { Text("15.04.1995") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(pinfl, { pinfl = it.filter(Char::isDigit).take(14) }, label = { Text("JSHSHIR (14 raqam)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(phone, { raw ->
                        val digits = raw.filter(Char::isDigit)
                        val national = if (digits.startsWith("998")) digits.drop(3) else digits
                        phone = if (national.isBlank()) "" else "+998" + national.take(9)
                    }, label = { Text("Telefon raqami") }, placeholder = { Text("+998 90 123 45 67") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                    OutlinedTextField(address, { address = it }, label = { Text("Yashash manzili") }, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("ISH JOYI VA DAROMAD KATEGORIYASI", color = Green, fontWeight = FontWeight.Bold)
                    Text("Quyidagi 4 kategoriyadan bittasini tanlash majburiy.", color = SecondaryText, fontSize = 12.sp)
                    incomeOptions.forEach { option ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (incomeType == option.first) Green.copy(alpha = 0.12f) else LightGreen).clickable { incomeType = option.first; incomeSource = "" }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = incomeType == option.first, onClick = { incomeType = option.first; incomeSource = "" })
                            Text(option.second, color = PrimaryText, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (incomeType == "informal") {
                        Text("Norasmiy daromad manbasi", color = Green, fontWeight = FontWeight.Bold)
                        listOf("Avtomobil daromadi", "Xonadon egasi", "Karta aylanmasi").forEach { source ->
                            Row(Modifier.fillMaxWidth().clickable { incomeSource = source }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = incomeSource == source, onClick = { incomeSource = source }); Text(source, color = PrimaryText)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(offer, { offer = it }); Text("Ommaviy oferta shartlariga roziman", fontSize = 12.sp, color = PrimaryText) }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(consent, { consent = it }); Text("Shaxsiy ma’lumotlarni qayta ishlashga roziman", fontSize = 12.sp, color = PrimaryText) }
                    Button(enabled = !busy, onClick = {
                        val parsedBirth = runCatching { java.time.LocalDate.parse(birthDate, java.time.format.DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT)) }.getOrNull()
                        val age = parsedBirth?.let { java.time.Period.between(it, java.time.LocalDate.now()).years } ?: -1
                        val digits = phone.filter(Char::isDigit)
                        val phonePrefix = if (digits.length >= 5) digits.substring(3, 5) else ""
                        val phoneValid = phone.startsWith("+998") && digits.length == 12 && digits.startsWith("998") && phonePrefix in listOf("99", "87", "88", "90", "91", "95", "70", "77", "92", "93", "94", "33")
                        if (fullName.trim().length < 2 || passportSeries !in listOf("AD", "AB", "AC", "AE", "AF") || passportNumber.length != 7 || parsedBirth == null || age !in 18..70 || phoneValid.not() || address.isBlank() || pinfl.length != 14 || incomeType.isBlank() || (incomeType == "informal" && incomeSource.isBlank()) || !offer || !consent) {
                            message = when {
                                parsedBirth == null -> "Tug‘ilgan sanani KK.OO.YYYY formatida to‘g‘ri kiriting."
                                age !in 18..70 -> "Mijoz yoshi 18–70 oralig‘ida bo‘lishi kerak. Hozirgi yosh: $age."
                                !phoneValid -> "Telefon +998 va ruxsat etilgan operator kodidan boshlanishi kerak."
                                else -> "Pasport, F.I.Sh., manzil, JSHSHIR, daromad kategoriyasi va roziliklarni tekshiring."
                            }
                        } else {
                            busy = true
                            scope.launch {
                                try {
                                    val body = JSONObject().put("full_name", fullName.trim()).put("birth_date", parsedBirth!!.toString()).put("passport_number", passportSeries + passportNumber).put("pinfl", pinfl).put("phone", phone.trim()).put("address", address.trim()).put("income_type", incomeType).put("income_source", if (incomeSource.isBlank()) JSONObject.NULL else incomeSource).put("offer_accepted", offer).put("personal_data_consent", consent)
                                    val result = JSONObject(api("POST", "/customers", session.token, body))
                                    customerId = result.optInt("id")
                                    if (customerId <= 0) throw Exception("Server mijoz ID raqamini qaytarmadi")
                                    message = "Mijoz saqlandi. ID: " + customerId
                                    stage = 1
                                } catch (e: Exception) { message = e.message ?: "Mijoz saqlanmadi" }
                                finally { busy = false }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text(if (busy) "Saqlanmoqda…" else "SAQLASH VA KEYINGI") }
                }
            }
        } else if (stage == 1) {
            Card(colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Shartnoma", color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Mijoz ID: " + customerId + " • Daromad: " + (incomeOptions.firstOrNull { it.first == incomeType }?.second ?: ""), color = SecondaryText, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(LightGreen).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("Tovarlar", "Shartnoma", "Kafillar").forEach { tab ->
                            Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (contractTab == tab) Green else Color.Transparent).clickable { contractTab = tab }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) { Text(tab, color = if (contractTab == tab) Color.White else PrimaryText, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        }
                    }
                    when (contractTab) {
                        "Tovarlar" -> {
                            Box {
                                OutlinedButton(
                                    onClick = { showCategoryMenu = true },
                                    modifier = Modifier.fillMaxWidth().height(56.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                                            Text("Tovar kategoriyasi", color = SecondaryText, fontSize = 11.sp)
                                            Text(category, color = PrimaryText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                        }
                                        Text("⌄", color = Green, fontSize = 22.sp)
                                    }
                                }
                                DropdownMenu(
                                    expanded = showCategoryMenu,
                                    onDismissRequest = { showCategoryMenu = false },
                                    modifier = Modifier.background(CardSurface)
                                ) {
                                    catalogCategories.forEach { value ->
                                        val categoryCount = (0 until catalogRows.length()).count { index ->
                                            catalogRows.optJSONObject(index)?.optString("category")?.trim().equals(value.trim(), ignoreCase = true)
                                        }
                                        DropdownMenuItem(
                                            text = {
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(value, color = PrimaryText, modifier = Modifier.weight(1f))
                                                    Text(categoryCount.toString(), color = SecondaryText, fontSize = 11.sp)
                                                }
                                            },
                                            onClick = {
                                                category = value
                                                productName = ""
                                                modelQuery = ""
                                                modelMenu = false
                                                showCategoryMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                            Box {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            try {
                                                supplierRows = JSONArray(api("GET", "/suppliers", session.token))
                                                supplierMenu = true
                                                message = if (supplierRows.length() == 0) "Faol ta’minotchi topilmadi. Administrator bo‘limidan ta’minotchi qo‘shing." else ""
                                            } catch (e: Exception) {
                                                supplierMenu = false
                                                message = "Ta’minotchilar yuklanmadi: " + (e.message ?: "Server xatosi")
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().height(56.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(supplier.ifBlank { "Ta’minotchini tanlang" }, modifier = Modifier.weight(1f), color = if (supplier.isBlank()) SecondaryText else PrimaryText)
                                        Text("⌄", color = Green, fontSize = 20.sp)
                                    }
                                }
                                DropdownMenu(expanded = supplierMenu, onDismissRequest = { supplierMenu = false }) {
                                    for (si in 0 until supplierRows.length()) {
                                        val supplierItem = supplierRows.getJSONObject(si)
                                        val supplierName = supplierItem.optString("name").trim()
                                        if (supplierName.isNotBlank()) {
                                            DropdownMenuItem(
                                                text = { Text(supplierName) },
                                                onClick = { supplier = supplierName; supplierMenu = false; message = "" }
                                            )
                                        }
                                    }
                                    if (supplierRows.length() == 0) {
                                        DropdownMenuItem(text = { Text("Faol ta’minotchi topilmadi") }, onClick = { supplierMenu = false })
                                    }
                                }
                            }
                            Box {
                                OutlinedTextField(modelQuery.ifBlank { productName }, { modelQuery = it; modelMenu = true }, label = { Text("Katalogdan mahsulot qidiring") }, placeholder = { Text("Masalan: iPhone 16 256 GB") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                val matches = (0 until catalogRows.length()).map { catalogRows.getJSONObject(it) }.filter { p ->
                                    p.optString("category").trim().equals(category.trim(), ignoreCase = true) &&
                                        (modelQuery.isBlank() ||
                                            p.optString("name").contains(modelQuery.trim(), ignoreCase = true) ||
                                            p.optString("brand").contains(modelQuery.trim(), ignoreCase = true))
                                }.take(40)
                                DropdownMenu(expanded = modelMenu && matches.isNotEmpty(), onDismissRequest = { modelMenu = false }) {
                                    matches.forEach { p -> DropdownMenuItem(text = { Text(p.optString("name")) }, onClick = { productName = p.optString("name"); modelQuery = productName; category = p.optString("category"); modelMenu = false }) }
                                }
                            }
                            OutlinedTextField(price, { price = it.filter(Char::isDigit) }, label = { Text("Bir dona narxi (UZS)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            OutlinedTextField(quantity, { quantity = it.filter(Char::isDigit).take(4) }, label = { Text("Miqdori") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            Text("Tovar summasi: " + money(base) + " UZS", color = Green, fontWeight = FontWeight.Bold)
                        }
                        "Shartnoma" -> {
                            Text("Daromad manbasi: " + incomeSource.ifBlank { "—" }, color = SecondaryText)
                            Text("Avto to‘lovni ulash / Karta ma’lumotlari", color = Green, fontWeight = FontWeight.Bold)
                            Text("Bank bilan avto-to‘lov integratsiyasi ulanmaguncha karta rekvizitlari kiritilmaydi.", color = SecondaryText, fontSize = 12.sp)
                            Text("Maxsus tarif", color = Green, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(3, 6, 12).forEach { month -> OutlinedButton(onClick = { term = month }) { Text("$month oy") } }
                            }
                            Text("Tarif ustamasi: " + markup + "%", color = PrimaryText)
                            OutlinedTextField(paymentDay, { paymentDay = it.filter(Char::isDigit).take(2) }, label = { Text("To‘lov sanasi (kun)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            Divider()
                            Text("NEXUS MDM — QURILMA RO‘YXATI", color = Green, fontWeight = FontWeight.Bold)
                            Text("Qurilma ma’lumotlari faqat shartnoma tasdiqlangach MDM serveriga yuboriladi. Bu yashirin bloklash yoki masofadan boshqarish vakolatini bermaydi.", color = SecondaryText, fontSize = 12.sp)
                            OutlinedTextField(deviceImei, { deviceImei = it.filter(Char::isDigit).take(15) }, label = { Text("Qurilma IMEI (15 raqam)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), readOnly = false)
                            OutlinedButton(onClick = {
                                if (ContextCompat.checkSelfPermission(imeiContext, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) showImeiCamera = true
                                else imeiCameraPermission.launch(android.Manifest.permission.CAMERA)
                            }, enabled = !imeiScanBusy, modifier = Modifier.fillMaxWidth()) {
                                Text(if (imeiScanBusy) "IMEI aniqlanmoqda…" else "📷 IMEI NI RASMDAN ANIQLASH")
                            }
                            if (imeiScanMessage.isNotBlank()) Text(imeiScanMessage, color = if (deviceImei.length == 15) Green else SecondaryText, fontSize = 12.sp)
                            OutlinedTextField(deviceBrand, { deviceBrand = it }, label = { Text("Qurilma brendi") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(deviceModel, { deviceModel = it }, label = { Text("Qurilma modeli") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(deviceConsent, { deviceConsent = it }); Text("Mijoz qurilma ma’lumotlarini NEXUS MDM tizimida ro‘yxatdan o‘tkazishga rozilik berdi.", fontSize = 12.sp, color = PrimaryText) }
                            Text("Shartnoma fayli shartnoma yaratilgach shakllantiriladi.", color = SecondaryText, fontSize = 12.sp)
                        }
                        else -> {
                            OutlinedTextField(guarantorName, { guarantorName = it }, label = { Text("Kafil F.I.Sh.") }, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(guarantorPhone, { guarantorPhone = it }, label = { Text("Kafil telefoni") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                            OutlinedTextField(guarantorPassport, { guarantorPassport = it }, label = { Text("Kafil pasporti") }, modifier = Modifier.fillMaxWidth())
                            Text("Kafil ma’lumotlari ixtiyoriy.", color = SecondaryText, fontSize = 12.sp)
                        }
                    }
                    Divider()
                    Text("SHARTNOMA GRAFIGI", color = Green, fontWeight = FontWeight.Bold)
                    Text("Tovar narxi: " + money(base) + " UZS", color = PrimaryText)
                    Text("Tarif ustamasi: " + markup + "%", color = PrimaryText)
                    Text("Shartnoma jami: " + money(total) + " UZS", color = Green, fontWeight = FontWeight.Bold)
                    Text("Oylik to‘lov: " + money(total / term) + " UZS", color = Green, fontWeight = FontWeight.Bold)
                    Text("Kredit limiti: " + money(creditLimit.toDouble()) + " UZS", color = SecondaryText)
                    if (message.isNotBlank()) Text(message, color = Color.Red, fontSize = 12.sp)
                    Button(enabled = !busy, onClick = {
                        if (productName.trim().length < 2 || supplier.trim().length < 2 || (quantity.toIntOrNull() ?: 0) < 1 || (price.toDoubleOrNull() ?: 0.0) <= 0 || base > creditLimit || (paymentDay.toIntOrNull() ?: 0) !in 1..28 || (guarantorName.isNotBlank() && guarantorPhone.filter(Char::isDigit).length < 7) || deviceImei.length != 15 || deviceBrand.trim().length < 2 || deviceModel.trim().isBlank() || !deviceConsent) {
                            message = "Tovar, ta’minotchi, narx, limit, IMEI (15 raqam), brend, model va mijoz roziligini tekshiring."
                        } else {
                            busy = true
                            scope.launch {
                                try {
                                    val guarantors = JSONArray()
                                    if (guarantorName.isNotBlank()) guarantors.put(JSONObject().put("full_name", guarantorName.trim()).put("phone", guarantorPhone.trim()).put("passport_number", guarantorPassport.trim()))
                                    val financeBody = JSONObject().put("customer_id", customerId).put("income_type", incomeType).put("term_months", term).put("payment_day", paymentDay.toInt()).put("products", JSONArray().put(JSONObject().put("name", productName.trim()).put("category", category).put("supplier", supplier.trim()).put("unit_price", price.toDouble()).put("quantity", quantity.toInt()))).put("guarantors", guarantors)
                                    val finance = JSONObject(api("POST", "/finance-applications", session.token, financeBody))
                                    val financeId = finance.optInt("id")
                                    if (financeId <= 0) throw Exception("Moliyalashtirish ID raqami qaytmadi")
                                    val contract = JSONObject(api("POST", "/contracts", session.token, JSONObject().put("customer_id", customerId).put("finance_application_id", financeId).put("supplier", supplier.trim()).put("device_imei", deviceImei).put("device_brand", deviceBrand.trim()).put("device_model", deviceModel.trim()).put("device_consent", deviceConsent)))
                                    contractCode = contract.optString("contract_code")
                                    if (contractCode.isBlank()) throw Exception("Shartnoma raqami qaytmadi")
                                    message = "Shartnoma yaratildi: " + contractCode
                                    stage = 2
                                } catch (e: Exception) { message = e.message ?: "Shartnoma yaratilmadi" }
                                finally { busy = false }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text(if (busy) "Yaratilmoqda…" else "SHARTNOMANI YARATISH") }
                    OutlinedButton(onClick = { stage = 0 }, modifier = Modifier.fillMaxWidth()) { Text("MIJOZ ANKETASIGA QAYTISH") }
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("✓ Shartnoma yaratildi", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("Shartnoma raqami", color = SecondaryText)
                    Text(contractCode, color = Green, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Text("Tovar: " + productName, color = PrimaryText)
                    Text("Ta’minotchi: " + supplier, color = PrimaryText)
                    Text("Shartnoma summasi: " + money(base) + " UZS", color = PrimaryText)
                    Text("To‘lov grafigi: " + term + " oy • " + money(total / term) + " UZS / oy", color = PrimaryText)
                    Text("Chiqim va faktura summasi hamda ta’minotchisi serverda ushbu shartnomaga bog‘landi.", color = Green, fontSize = 12.sp)
                    Button(onClick = back, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("TUGATISH") }
                }
            }
        }
        if (message.isNotBlank() && stage != 1) Text(message, color = if (stage == 2) Green else Color.Red, fontSize = 12.sp)
        Spacer(Modifier.height(18.dp))
    }
}
@Composable
fun ApiPage(session: Session, page: String, back: () -> Unit, selectedContractCode: String = "", onOpenStock: (String) -> Unit = {}, onOpenInvoice: (String, String) -> Unit = { _, _ -> }, selectedStockAmount: String = "", onContractCreated: (String) -> Unit = {}, onStartWorkflow: () -> Unit = {}, onUseCustomerForContract: (JSONObject) -> Unit = {}, onOpenFinanceApplications: () -> Unit = {}) {
    val title = when (page) {
        "workflow", "customers" -> "So‘rovnoma • 1/4 Mijoz"
        "contracts" -> "So‘rovnoma • 2/4 Shartnoma"
        "stock" -> "So‘rovnoma • 3/4 Chiqim"
        "invoices" -> "So‘rovnoma • 4/4 Faktura"
        "search" -> "Mijoz qidirish"
        "applications" -> "Moliyalashtirish arizalari"
        "employees" -> "Xodimlar"
        "suppliers" -> "Ta’minotchilar"
        "reports" -> "Hisobotlar"
        else -> "Faoliyat tarixi"
    }
    var raw by remember(page) { mutableStateOf("") }
    var loading by remember(page) { mutableStateOf(true) }
    var error by remember(page) { mutableStateOf("") }
    var refresh by remember(page) { mutableIntStateOf(0) }
    var selectedContractDate by remember(page) { mutableStateOf(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tashkent")).toString()) }
    var showContractDatePicker by remember { mutableStateOf(false) }
    var dialog by remember(page) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(page, refresh, selectedContractDate) {
        loading = true
        error = ""
        try {
            raw = when (page) {
                "customers", "search", "workflow" -> api("GET", "/customers", session.token)
                "applications" -> api("GET", "/finance-applications", session.token)
                "employees" -> api("GET", "/users", session.token)
                "suppliers" -> api("GET", "/suppliers", session.token)
                "audit" -> api("GET", "/audit", session.token)
                "reports" -> api("GET", "/reports/summary", session.token)
                "contracts" -> api("GET", "/contracts?contract_date=" + selectedContractDate, session.token)
                "stock" -> api("GET", "/stock-outs", session.token)
                "invoices" -> api("GET", "/invoices", session.token)
                else -> "[]"
            }
        } catch (e: Exception) { error = e.message ?: "Ma’lumot yuklanmadi" }
        finally { loading = false }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        if (page !in listOf("contracts", "stock", "invoices")) {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("‹ Orqaga", color = Green, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { back() }.padding(8.dp))
                Text(title, Modifier.weight(1f), color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("↻", color = Green, fontSize = 24.sp, modifier = Modifier.clickable { refresh++ }.padding(8.dp))
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }

        if (page == "employees" && session.role != "admin") {
            MessageCard("Xodimlar bo‘limi faqat administrator uchun.")
        } else if (page == "audit" && session.role != "admin") {
            MessageCard("Faoliyat tarixi faqat administrator uchun.")
        } else if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Green) }
        } else if (error.isNotBlank()) {
            Column {
                MessageCard(error)
                Button(onClick = { refresh++ }, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Qayta urinish") }
            }
        } else {
            when (page) {
                "customers" -> {
                    ActionButton("＋ Yangi mijoz") { onStartWorkflow() }
                    CustomerSearchRows(session, onUseCustomerForContract)
                }
                "workflow" -> {
                    ActionButton("＋ Yangi mijoz") { onStartWorkflow() }
                    CustomerSearchRows(session, onUseCustomerForContract)
                }
                "search" -> CustomerSearchRows(session, onUseCustomerForContract)
                "contracts" -> {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Shartnomalar sanasi", color = SecondaryText, fontSize = 12.sp)
                            Text(selectedContractDate, color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        }
                        OutlinedButton(onClick = { showContractDatePicker = true }) { Text("▦ Kalendar") }
                        Text("↻", color = Green, fontSize = 23.sp, modifier = Modifier.clickable { refresh++ }.padding(start = 12.dp, end = 4.dp))
                    }
                    ActionButton("＋ Yangi mijoz va shartnoma") { onStartWorkflow() }
                    ContractRows(raw, session, { refresh++ }, onOpenStock, onOpenFinanceApplications)
                }
                "stock" -> StockRows(raw, session, { refresh++ })
                "invoices" -> InvoiceRows(raw, session) { refresh++ }
                "applications" -> {
                    ActionButton("＋ Yangi ariza") { dialog = true }
                    FinanceApplicationRows(raw, session) { refresh++ }
                }
                "employees" -> {
                    ActionButton("＋ Xodim qo‘shish") { dialog = true }
                    EmployeeRows(raw, session) { refresh++ }
                }
                "suppliers" -> SupplierManagementPage(raw, session, { refresh++ })
                "audit" -> AuditRows(raw)
                "reports" -> ReportRows(raw)
            }
        }
    }

    if (showContractDatePicker) {
        val initial = try { java.time.LocalDate.parse(selectedContractDate) } catch (_: Exception) { java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tashkent")) }
        android.app.DatePickerDialog(
            LocalContext.current,
            { _, year, month, day -> selectedContractDate = "%04d-%02d-%02d".format(year, month + 1, day); refresh++ },
            initial.year, initial.monthValue - 1, initial.dayOfMonth
        ).apply { setOnDismissListener { showContractDatePicker = false } }.show()
        showContractDatePicker = false
    }
    if (dialog) {
        when (page) {
            "customers", "workflow" -> CustomerForm(
                sessionToken = session.token,
                close = { dialog = false },
                save = { name, phone, address, birthDate, passportSeries, passportNumber, pinfl, photoData, incomeType, offerAccepted, personalDataConsent ->
                    scope.launch {
                        try {
                            val isoBirthDate = if (birthDate.isBlank()) "" else {
                                val parts = birthDate.split(".")
                                if (parts.size == 3 && parts[0].length == 2 && parts[1].length == 2 && parts[2].length == 4)
                                    parts[2] + "-" + parts[1] + "-" + parts[0]
                                else ""
                            }
                            val customerBody = JSONObject()
                                .put("full_name", name)
                                .put("phone", phone)
                                .put("address", if (address.isBlank()) JSONObject.NULL else address)
                                .put("birth_date", if (isoBirthDate.isBlank()) JSONObject.NULL else isoBirthDate)
                                .put("passport_number", if (passportSeries.isBlank() && passportNumber.isBlank()) JSONObject.NULL else passportSeries + passportNumber)
                                .put("pinfl", if (pinfl.isBlank()) JSONObject.NULL else pinfl)
                                .put("photo_data", if (photoData.isBlank()) JSONObject.NULL else photoData)
                                .put("income_type", incomeType)
                                .put("offer_accepted", offerAccepted)
                                .put("personal_data_consent", personalDataConsent)
                            val createdCustomer = JSONObject(api("POST", "/customers", session.token, customerBody))
                            val customerId = createdCustomer.optInt("id")
                            dialog = false
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "Saqlash xatosi"; dialog = false }
                    }
                }
            )
            "contracts" -> BusinessRecordForm(
                kind = "contract",
                close = { dialog = false },
                save = { customerId, _, _, _ ->
                    error = "Shartnoma faqat mijoz, tovar va ta’minotchi tanlangan to‘liq so‘rovnoma orqali yaratiladi."
                    dialog = false
                }
            )
            "stock" -> BusinessRecordForm(
                kind = "stock",
                initialContractCode = selectedContractCode,
                close = { dialog = false },
                save = { _, contractId, amount, _ ->
                    scope.launch {
                        try {
                            api("POST", "/stock-outs", session.token, JSONObject().put("contract_code", contractId.toString()).put("amount", amount.toDouble()))
                            dialog = false
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "Chiqim saqlanmadi"; dialog = false }
                    }
                }
            )
            "invoices" -> BusinessRecordForm(
                kind = "invoice",
                initialContractCode = selectedContractCode,
                initialAmount = selectedStockAmount,
                close = { dialog = false },
                save = { _, contractId, amount, supplier ->
                    scope.launch {
                        try {
                            api("POST", "/invoices", session.token, JSONObject().put("contract_code", contractId.toString()).put("amount", amount.toDouble()).put("supplier", supplier))
                            dialog = false
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "Faktura saqlanmadi"; dialog = false }
                    }
                }
            )
            "applications" -> FinanceApplicationForm(
                session = session,
                close = { dialog = false },
                save = { body ->
                    scope.launch {
                        try {
                            api("POST", "/finance-applications", session.token, body)
                            dialog = false
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "Ariza saqlash xatosi"; dialog = false }
                    }
                }
            )
            "employees" -> EmployeeForm(
                close = { dialog = false },
                save = { name, login, password, role ->
                    scope.launch {
                        try {
                            api("POST", "/users", session.token, JSONObject().put("full_name", name).put("username", login).put("password", password).put("role", role))
                            dialog = false
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "Saqlash xatosi"; dialog = false }
                    }
                }
            )
        }
    }
}

@Composable
fun ActionButton(label: String, action: () -> Unit) {
    Button(onClick = action, modifier = Modifier.fillMaxWidth().padding(bottom = 9.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) {
        Text(label)
    }
}

@Composable
fun MessageCard(message: String) {
    Card(Modifier.fillMaxWidth().padding(vertical = 5.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
        Text(message, Modifier.padding(16.dp), color = Color.DarkGray)
    }
}

@Composable
fun ContractRows(raw: String, session: Session, changed: () -> Unit, onOpenStock: (String) -> Unit = {}, onOpenFinanceApplications: () -> Unit = {}) {
    val arr = remember(raw) { JSONArray(raw) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expandedId by remember { mutableIntStateOf(-1) }
    var signingId by remember { mutableIntStateOf(0) }
    var showSignatureDialog by remember { mutableStateOf(false) }
    var signingStatus by remember { mutableStateOf("approved") }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (arr.length() == 0) item { MessageCard("Hozircha shartnomalar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            val id = o.optInt("id")
            val status = o.text("status")
            val expanded = expandedId == id
            val products = o.optJSONArray("products") ?: JSONArray()
            Card(
                Modifier.fillMaxWidth().clickable { expandedId = if (expanded) -1 else id },
                colors = CardDefaults.cardColors(containerColor = CardSurface),
                shape = RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (darkMode.value) Color(0xFF34445C) else Color(0xFFE3E7E5)),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Mijozning F.I.O si:", color = Color.Gray, fontSize = 12.sp)
                    Text(o.text("customer_name"), color = Green, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(5.dp))
                    Text("Shartnoma kodi: " + o.text("contract_code") + "  •  ID: #" + o.optInt("id"))
                    Text("Sanasi: " + o.text("created_at").take(10))
                    Text("Umumiy summa: " + String.format("%,.0f", o.optDouble("total_amount", o.optDouble("amount"))) + " so‘m")
                    Text(if (expanded) "Tafsilotlarni yopish ▲" else "Kim olgan, nima olgan va narxini ko‘rish ▼", color = Green, fontSize = 12.sp)
                    if (expanded) {
                        HorizontalDivider()
                        Text("Mijoz: " + o.text("customer_name"), fontWeight = FontWeight.SemiBold)
                        Text("Ta’minotchi: " + o.text("supplier"))
                        Text("TOVARLAR", color = Green, fontWeight = FontWeight.Bold)
                        for (j in 0 until products.length()) {
                            val p = products.optJSONObject(j) ?: continue
                            Text("• " + p.optString("name") + " × " + p.optInt("quantity", 1))
                            Text("Tannarxi: " + String.format("%,.0f", p.optDouble("unit_price")) + " so‘m | Jami: " + String.format("%,.0f", p.optDouble("line_total")) + " so‘m", color = SecondaryText, fontSize = 12.sp)
                        }
                    }
                    Text("Status: " + when(status) { "approved" -> "Shartnoma tasdiqlangan"; "rejected" -> "Rad etilgan"; else -> "Tasdiqlash kutilmoqda" }, color = if(status=="approved") Green else Color(0xFF9A6700), fontWeight = FontWeight.SemiBold)
                    val financeId = o.optInt("finance_application_id")
                    val financeStatus = o.optString("finance_status", "")
                    if (financeId > 0) {
                        Text("Moliyalashtirish arizasi #$financeId: " + when(financeStatus) {
                            "approved" -> "Tasdiqlangan"
                            "rejected" -> "Rad etilgan"
                            "pending" -> "Tasdiqlash kutilmoqda"
                            else -> "Topilmadi"
                        }, color = when(financeStatus) { "approved" -> Green; "rejected" -> Color(0xFFD32F2F); else -> Color(0xFF9A6700) }, fontWeight = FontWeight.SemiBold)
                        if (financeStatus != "approved" && status == "pending") {
                            OutlinedButton(onClick = onOpenFinanceApplications, modifier = Modifier.fillMaxWidth()) {
                                Text("Moliyalashtirish arizasini ochish / tasdiqlash")
                            }
                        }
                    }
                    if(status=="pending" && (session.role=="manager" || session.role=="admin")) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick={ signingId = id; signingStatus = "approved"; showSignatureDialog = true }, colors=ButtonDefaults.buttonColors(containerColor=Green)) { Text("✍ Imzo + tasdiqlash") }
                            OutlinedButton(onClick={ signingId = id; signingStatus = "rejected"; showSignatureDialog = true }) { Text("Imzo + rad etish") }
                        }
                    }
                    if (status == "approved") Text("Chiqim avtomatik yaratildi", color = Green, fontSize = 12.sp)
                }
            }
        }
    }
    if (showSignatureDialog) {
        SignatureDialog(
            title = "Shartnoma bo‘yicha imzo",
            onDismiss = { showSignatureDialog = false; signingId = 0 },
            onConfirm = { signature ->
                val id = signingId
                val status = signingStatus
                showSignatureDialog = false
                signingId = 0
                scope.launch {
                    try {
                        api("PATCH", "/contracts/$id/review", session.token,
                            JSONObject().put("status", status).put("signature_data", signature))
                        changed()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, e.message ?: "Tasdiqlash xatosi", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
fun StockRows(raw: String, session: Session, changed: () -> Unit, onOpenInvoice: (String, String) -> Unit = { _, _ -> }) {
    val arr = remember(raw) { JSONArray(raw) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expandedId by remember { mutableIntStateOf(-1) }
    var signingId by remember { mutableIntStateOf(0) }
    var showSignatureDialog by remember { mutableStateOf(false) }
    var signingStatus by remember { mutableStateOf("approved") }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if(arr.length()==0) item { MessageCard("Hozircha chiqim tovarlar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o=arr.getJSONObject(i); val id=o.optInt("id"); val status=o.text("status")
            val expanded=expandedId==id
            val products=o.optJSONArray("products") ?: JSONArray()
            Card(Modifier.fillMaxWidth().clickable { expandedId=if(expanded)-1 else id }, colors=CardDefaults.cardColors(containerColor=CardSurface), shape=RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Mijozning F.I.O si:", color=SecondaryText, fontSize=12.sp)
                    Text(o.text("customer_name"), color=Green, fontWeight=FontWeight.Bold)
                    Text("Shartnoma kodi: " + o.text("contract_code"))
                    Text("Umumiy summa: " + String.format("%,.0f",o.optDouble("amount")) + " so‘m", fontWeight=FontWeight.Bold)
                    Text(if(expanded) "Tafsilotlarni yopish ▲" else "Summani bosib tovar nomi va tannarxini ko‘rish ▼", color=Green, fontSize=12.sp)
                    if(expanded) {
                        HorizontalDivider()
                        Text("Ta’minotchi: " + o.optString("supplier"))
                        for(j in 0 until products.length()) {
                            val p=products.optJSONObject(j) ?: continue
                            Text("• " + p.optString("name") + " × " + p.optInt("quantity",1), fontWeight=FontWeight.SemiBold)
                            Text("Tannarxi: " + String.format("%,.0f",p.optDouble("unit_price")) + " so‘m × " + p.optInt("quantity",1) + " = " + String.format("%,.0f",p.optDouble("line_total")) + " so‘m", color=SecondaryText, fontSize=12.sp)
                        }
                    }
                    Text("Status: " + if(status=="approved") "Tasdiqlangan" else if(status=="rejected") "Rad etilgan" else "Tasdiqlash kutilmoqda", color=if(status=="approved") Green else Color(0xFF9A6700), fontWeight=FontWeight.SemiBold)
                    if(status=="pending" && (session.role=="manager" || session.role=="admin")) {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={ signingId = id; signingStatus = "approved"; showSignatureDialog = true },colors=ButtonDefaults.buttonColors(containerColor=Green)){Text("✍ Imzo + tasdiqlash")}
                            OutlinedButton(onClick={ signingId = id; signingStatus = "rejected"; showSignatureDialog = true }){Text("Imzo + rad etish")}
                        }
                    }
                    if (status == "approved") Text("Faktura avtomatik yaratildi", color = Green, fontSize = 12.sp)
                    if (o.text("signature_data").isNotBlank()) Text("✍ Imzo saqlangan", color = Green, fontSize = 12.sp)
                }
            }
        }
    }
    if (showSignatureDialog) {
        SignatureDialog(
            title = "Chiqim bo‘yicha imzo",
            onDismiss = { showSignatureDialog = false; signingId = 0 },
            onConfirm = { signature ->
                val id = signingId
                val status = signingStatus
                showSignatureDialog = false
                signingId = 0
                scope.launch {
                    try {
                        api("PATCH", "/stock-outs/$id/review", session.token,
                            JSONObject().put("status", status).put("signature_data", signature))
                        changed()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, e.message ?: "Tasdiqlash xatosi", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
fun InvoiceRows(raw: String, session: Session, changed: () -> Unit) {
    val arr=remember(raw){JSONArray(raw)}
    val context = LocalContext.current
    val scope=rememberCoroutineScope()
    var expandedId by remember { mutableIntStateOf(-1) }
    var signingId by remember { mutableIntStateOf(0) }
    var showSignatureDialog by remember { mutableStateOf(false) }
    var signingStatus by remember { mutableStateOf("approved") }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(arr.length()==0) item { MessageCard("Hozircha fakturalar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o=arr.getJSONObject(i); val id=o.optInt("id"); val status=o.text("status")
            val expanded=expandedId==id
            val products=o.optJSONArray("products") ?: JSONArray()
            Card(
                Modifier.fillMaxWidth().clickable { expandedId=if(expanded)-1 else id },
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE3E7E5)),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Ta’minotchi:",color=SecondaryText,fontSize=12.sp)
                    Text(o.text("supplier"),color=Green,fontWeight=FontWeight.Bold)
                    Text("Summa: " + String.format("%,.0f",o.optDouble("amount")) + " UZS")
                    Text("Shartnoma kodi: " + o.text("contract_code"))
                    Text(if(expanded) "Faktura tafsilotlarini yopish ▲" else "Ta’minotchi va tovar tafsilotlarini ko‘rish ▼", color=Green, fontSize=12.sp)
                    if(expanded) {
                        HorizontalDivider()
                        Text("Mijoz: " + o.optString("customer_name"))
                        Text("Ta’minotchi: " + o.text("supplier"))
                        for(j in 0 until products.length()) {
                            val p=products.optJSONObject(j) ?: continue
                            Text("• " + p.optString("name") + " × " + p.optInt("quantity",1), fontWeight=FontWeight.SemiBold)
                            Text("Tannarxi: " + String.format("%,.0f",p.optDouble("unit_price")) + " so‘m | Jami: " + String.format("%,.0f",p.optDouble("line_total")) + " so‘m", color=SecondaryText, fontSize=12.sp)
                        }
                    }
                    Text("Status: " + if(status=="approved") "Faktura tasdiqlandi" else if(status=="rejected") "Rad etildi" else "Tasdiqlash kutilmoqda",color=if(status=="approved") Green else Color(0xFF9A6700),fontWeight=FontWeight.SemiBold)
                    if(status=="pending" && (session.role=="manager" || session.role=="admin")) {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={ signingId = id; signingStatus = "approved"; showSignatureDialog = true },colors=ButtonDefaults.buttonColors(containerColor=Green)){Text("✍ Imzo + tasdiqlash")}
                            OutlinedButton(onClick={ signingId = id; signingStatus = "rejected"; showSignatureDialog = true }){Text("Imzo + rad etish")}
                        }
                    }
                    if (o.text("signature_data").isNotBlank()) Text("✍ Imzo saqlangan", color = Green, fontSize = 12.sp)
                }
            }
        }
    }
    if (showSignatureDialog) {
        SignatureDialog(
            title = "Faktura bo‘yicha imzo",
            onDismiss = { showSignatureDialog = false; signingId = 0 },
            onConfirm = { signature ->
                val id = signingId
                val status = signingStatus
                showSignatureDialog = false
                signingId = 0
                scope.launch {
                    try {
                        api("PATCH", "/invoices/$id/review", session.token,
                            JSONObject().put("status", status).put("signature_data", signature))
                        changed()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, e.message ?: "Tasdiqlash xatosi", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
fun SignatureDialog(title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val points = remember { mutableStateListOf<Offset>() }
    var padWidth by remember { mutableFloatStateOf(1f) }
    var padHeight by remember { mutableFloatStateOf(1f) }
    var problem by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Green, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Barmog‘ingiz bilan pastdagi maydonga imzo chizing.", color = PrimaryText, fontSize = 13.sp)
                Canvas(
                    Modifier.fillMaxWidth().height(170.dp)
                        .background(Color.White, RoundedCornerShape(10.dp))
                        .border(1.dp, Color.LightGray, RoundedCornerShape(10.dp))
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = {
                                    padWidth = size.width.toFloat()
                                    padHeight = size.height.toFloat()
                                    points.add(it)
                                },
                                onDrag = { change, _ ->
                                    points.add(change.position)
                                    change.consume()
                                }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { padWidth = size.width.toFloat(); padHeight = size.height.toFloat(); points.add(it) })
                        }
                ) {
                    points.zipWithNext().forEach { (a, b) ->
                        drawLine(Color.Black, a, b, strokeWidth = 4f)
                    }
                    if (points.size == 1) {
                        drawCircle(Color.Black, radius = 2.5f, center = points.first())
                    }
                }
                TextButton(onClick = { points.clear(); problem = "" }) { Text("Tozalash") }
                if (problem.isNotBlank()) Text(problem, color = Color.Red, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (points.size < 3) {
                        problem = "Avval barmog‘ingiz bilan imzo chizing."
                    } else {
                        try {
                            val bitmap = Bitmap.createBitmap(900, 450, Bitmap.Config.ARGB_8888)
                            val canvas = android.graphics.Canvas(bitmap)
                            canvas.drawColor(android.graphics.Color.WHITE)
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                color = android.graphics.Color.BLACK
                                strokeWidth = 8f
                                style = android.graphics.Paint.Style.STROKE
                                strokeCap = android.graphics.Paint.Cap.ROUND
                                strokeJoin = android.graphics.Paint.Join.ROUND
                            }
                            val scaleX = 900f / padWidth.coerceAtLeast(1f)
                            val scaleY = 450f / padHeight.coerceAtLeast(1f)
                            for (index in 0 until points.lastIndex) {
                                canvas.drawLine(
                                    points[index].x * scaleX,
                                    points[index].y * scaleY,
                                    points[index + 1].x * scaleX,
                                    points[index + 1].y * scaleY,
                                    paint
                                )
                            }
                            val output = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                            bitmap.recycle()
                            onConfirm(Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
                        } catch (e: Exception) {
                            problem = "Imzoni tayyorlashda xatolik yuz berdi."
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Green)
            ) { Text("Imzoni saqlash") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Bekor qilish") } }
    )
}

@Composable
fun BusinessRecordForm(kind: String, close: () -> Unit, save: (Int, Int, String, String) -> Unit, initialContractCode: String = "", initialAmount: String = "") {
    var customerId by remember { mutableStateOf("") }
    var contractId by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var supplier by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    LaunchedEffect(initialContractCode, initialAmount) { if (initialContractCode.isNotBlank()) contractId = initialContractCode.filter(Char::isDigit); if (initialAmount.isNotBlank()) amount = initialAmount }
    val isContract=kind=="contract"
    val isStock=kind=="stock"
    val title=if(isContract) "Shartnomaga so‘rov" else if(isStock) "Chiqim tovar" else "Yangi faktura"
    AlertDialog(
        onDismissRequest=close,
        title={Text(title,color=Green,fontWeight=FontWeight.Bold)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(isContract) OutlinedTextField(customerId,{customerId=it.filter(Char::isDigit)},label={Text("Mijoz ID raqami")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                else {
                    OutlinedTextField(contractId,{contractId=it.filter(Char::isDigit)},label={Text("Shartnoma kodi (masalan 1000690587)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                    OutlinedTextField(amount,{amount=it.filter{ch->ch.isDigit()||ch=='.'}},label={Text("Summa (UZS)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),singleLine=true)
                    if(!isStock) OutlinedTextField(supplier,{supplier=it},label={Text("Ta’minotchi nomi")},singleLine=true)
                }
                if(problem.isNotBlank()) Text(problem,color=Color.Red,fontSize=12.sp)
            }
        },
        confirmButton={
            Button(onClick={
                val valid=if(isContract) customerId.toIntOrNull()!=null else contractId.toIntOrNull()!=null && amount.toDoubleOrNull()!=null && amount.toDoubleOrNull()!!>0 && (isStock || supplier.trim().length>=2)
                if(valid) save(customerId.toIntOrNull()?:0,contractId.toIntOrNull()?:0,amount,supplier.trim())
                else problem=if(isContract) "Mijoz ID raqamini kiriting." else "Shartnoma ID, summa va ta’minotchi ma’lumotlarini tekshiring."
            },colors=ButtonDefaults.buttonColors(containerColor=Green)){Text("Saqlash")}
        },
        dismissButton={TextButton(onClick=close){Text("Bekor qilish")}}
    )
}

@Composable
fun CustomerSearchRows(session: Session, onUseCustomerForContract: (JSONObject) -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(JSONArray()) }
    var searched by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Text("Mijozni telefon raqami orqali qidiring", color = PrimaryText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it; error = "" },
            label = { Text("Telefon raqami") },
            placeholder = { Text("+998 90 123 45 67") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            shape = RoundedCornerShape(14.dp)
        )
        Button(
            onClick = {
                val digits = query.filter(Char::isDigit)
                if (digits.length < 7) error = "Telefon raqamini to‘liqroq kiriting."
                else {
                    loading = true
                    error = ""
                    scope.launch {
                        try {
                            val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8")
                            results = JSONArray(api("GET", "/customers?phone=" + encoded, session.token))
                            searched = true
                        } catch (e: Exception) { error = e.message ?: "Qidiruvda xatolik" }
                        finally { loading = false }
                    }
                }
            },
            enabled = !loading,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Green)
        ) { Text(if (loading) "Qidirilmoqda…" else "MIJOZNI TOPISH") }
        if (error.isNotBlank()) Text(error, color = Color.Red, modifier = Modifier.padding(8.dp))
        if (searched && !loading && results.length() == 0) MessageCard("Bu telefon raqami bilan mijoz topilmadi. Yangi mijoz qo‘shishingiz mumkin.")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items((0 until results.length()).toList()) { i ->
                val item = results.getJSONObject(i)
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.text("full_name"), color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("Telefon: " + item.text("phone"))
                        Text("Manzil: " + item.text("address"))
                        Text("Pasport: " + item.text("passport_number"))
                        Text("Mijoz ID: #" + item.optInt("id"), color = SecondaryText, fontSize = 12.sp)
                        Button(
                            onClick = { onUseCustomerForContract(JSONObject(item.toString())) },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Green)
                        ) { Text("SHU MIJOZGA SHARTNOMA TUZISH") }
                    }
                }
            }
        }
    }
}

@Composable
fun CustomerRows(raw: String, onCreateContract: (Int) -> Unit = {}) {
    val arr = remember(raw) { JSONArray(raw) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (arr.length() == 0) item { MessageCard("Hozircha mijozlar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            val photo = o.text("photo_data")
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (photo.isNotBlank()) {
                        val bitmap = remember(photo) {                            try {
                                val bytes = Base64.decode(photo, Base64.DEFAULT)
                                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            } catch (_: Exception) { null }
                        }
                        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "Mijoz surati", modifier = Modifier.size(64.dp))
                        else Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { Text("👤") }
                    } else {
                        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { Text("👤", fontSize = 28.sp) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("#" + o.optInt("id") + "  " + o.text("full_name"), color = Green, fontWeight = FontWeight.Bold)
                        Text("Telefon: " + o.text("phone"))
                        Text("Tug‘ilgan sana: " + o.text("birth_date"))
                        Text("Pasport: " + o.text("passport_number"))
                        Text("JSHSHIR: " + o.text("pinfl"))
                        Text("Manzil: " + o.text("address"))
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { onCreateContract(o.optInt("id")) },
                            colors = ButtonDefaults.buttonColors(containerColor = Green),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("📄 Shartnoma yaratish") }
                    }
                }
            }
        }
    }
}



private class FinanceProductDraft {
    var name by mutableStateOf("")
    var category by mutableStateOf("")
    var supplier by mutableStateOf("")
    var price by mutableStateOf("")
    var quantity by mutableStateOf("1")
}

@Composable
fun FinanceApplicationForm(session: Session, close: () -> Unit, save: (JSONObject) -> Unit) {
    val scope = rememberCoroutineScope()
    var customerId by remember { mutableStateOf("") }
    var term by remember { mutableStateOf("12") }
    var paymentDay by remember { mutableStateOf("1") }
    var incomeType by remember { mutableStateOf("informal") }
    var incomeExpanded by remember { mutableStateOf(false) }
    var guarantorName by remember { mutableStateOf("") }
    var guarantorPhone by remember { mutableStateOf("") }
    var guarantorPassport by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    val products = remember { mutableStateListOf(FinanceProductDraft()) }
    var supplierRows by remember { mutableStateOf(JSONArray()) }
    var catalogRows by remember { mutableStateOf(JSONArray()) }
    var supplierExpanded by remember { mutableStateOf(-1) }
    var categoryExpanded by remember { mutableStateOf(-1) }
    var modelExpanded by remember { mutableStateOf(-1) }
    var catalogMessage by remember { mutableStateOf("") }
    var catalogLoading by remember { mutableStateOf(false) }
    suspend fun reloadSupplierCatalog() {
        catalogLoading = true
        catalogMessage = ""
        try {
            supplierRows = JSONArray(api("GET", "/suppliers", session.token))
            val catalogResponse = JSONObject(api("GET", "/catalog", session.token))
            catalogRows = catalogResponse.optJSONArray("items") ?: JSONArray()
            if (catalogRows.length() == 0) catalogMessage = "Katalog bo‘sh qaytdi. Server katalogini tekshiring."
        } catch (e: Exception) {
            catalogMessage = e.message ?: "Ta’minotchi yoki katalog yuklanmadi."
        } finally { catalogLoading = false }
    }
    LaunchedEffect(session.token) { reloadSupplierCatalog() }
    val categories = listOf("Smartfonlar", "Maishiy texnikalar", "Qurilish mahsulotlari", "Qurilish uskunalari")
    Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = LightGreen) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(CardSurface).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("‹", color = Green, fontSize = 30.sp, modifier = Modifier.clickable { close() })
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Yangi ariza", color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Daromad turiga qarab limit va ustama hisoblanadi", color = Color.Gray, fontSize = 12.sp)
                    }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    OutlinedTextField(customerId, { customerId = it.filter(Char::isDigit) }, label = { Text("Mijoz ID raqami") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Text("MIJOZ DAROMADI", color = Green, fontWeight = FontWeight.Bold)
                    Box {
                        OutlinedTextField(
                            value = when(incomeType) { "budget" -> "Byudjet tashkiloti"; "formal" -> "Boshqa rasmiy daromad"; "pensioner" -> "Pensioner"; else -> "Norasmiy mijoz" },
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Daromad turi") },
                            modifier = Modifier.fillMaxWidth().clickable { incomeExpanded = true },
                            trailingIcon = { Text("⌄") }
                        )
                        DropdownMenu(expanded = incomeExpanded, onDismissRequest = { incomeExpanded = false }) {
                            listOf("informal" to "Norasmiy mijoz", "budget" to "Byudjet tashkiloti", "formal" to "Boshqa rasmiy daromad", "pensioner" to "Pensioner").forEach { option ->
                                DropdownMenuItem(text = { Text(option.second) }, onClick = { incomeType = option.first; incomeExpanded = false })
                            }
                        }
                    }
                    val creditLimit = when(incomeType) { "budget" -> 25000000; "formal" -> 15000000; "pensioner" -> 10000000; else -> 4000000 }
                    Text("Kredit limiti: " + String.format("%,d", creditLimit) + " so‘m", color = Green, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("TOVARLAR", color = Green, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(if (catalogLoading) "Yuklanmoqda…" else "↻ Yangilash", color = Green, modifier = Modifier.clickable { scope.launch { reloadSupplierCatalog() } }.padding(6.dp))
                    }
                    if (catalogMessage.isNotBlank()) Text(catalogMessage, color = Color(0xFFB3261E), fontSize = 12.sp)
                    Text("Katalogdagi mahsulotlar: " + catalogRows.length(), color = SecondaryText, fontSize = 11.sp)
                    products.forEachIndexed { index, item ->
                        Card(colors = CardDefaults.cardColors(containerColor = CardSurface), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Tovar " + (index + 1), Modifier.weight(1f), color = Green, fontWeight = FontWeight.Bold)
                                    if (products.size > 1) Text("O‘chirish", color = Color.Red, modifier = Modifier.clickable { products.removeAt(index) })
                                }
                                Text("TA’MINOTCHINI TANLANG", color = Green, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                if (supplierRows.length() == 0) {
                                    Text("Ta’minotchilar ro‘yxati bo‘sh. Admin bo‘limidan ta’minotchi yarating, so‘ng yangilang.", color = Color(0xFFB3261E), fontSize = 12.sp)
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        for (s in 0 until supplierRows.length()) {
                                            val supplierItem = supplierRows.getJSONObject(s)
                                            val supplierName = supplierItem.optString("name")
                                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (item.supplier == supplierName) Green.copy(alpha = 0.14f) else CardSurface).clickable { item.supplier = supplierName }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                RadioButton(selected = item.supplier == supplierName, onClick = { item.supplier = supplierName })
                                                Text(supplierName, color = PrimaryText, modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                                Text("KATEGORIYANI TANLANG", color = Green, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    categories.chunked(2).forEach { rowCats ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            rowCats.forEach { cat ->
                                                Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (item.category == cat) Green else CardSurface).clickable { item.category = cat; item.name = "" }.padding(vertical = 12.dp, horizontal = 5.dp), contentAlignment = Alignment.Center) {
                                                    Text(cat, color = if (item.category == cat) Color.White else PrimaryText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                                }
                                            }
                                            if (rowCats.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                                Box {
                                    OutlinedTextField(item.name, { item.name = it; modelExpanded = index }, label = { Text("Mahsulot modelini qidiring") }, placeholder = { Text("Model yoki brend nomi") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                    val matches = (0 until catalogRows.length()).map { catalogRows.getJSONObject(it) }.filter { p ->
                                        (item.category.isBlank() || p.optString("category") == item.category) &&
                                        (item.name.isBlank() || p.optString("name").contains(item.name, ignoreCase = true))
                                    }.take(30)
                                    DropdownMenu(expanded = modelExpanded == index && matches.isNotEmpty(), onDismissRequest = { modelExpanded = -1 }) {
                                        matches.forEach { p -> DropdownMenuItem(text = { Text(p.optString("name")) }, onClick = { item.name = p.optString("name"); item.category = p.optString("category"); modelExpanded = -1 }) }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(item.price, { item.price = it.filter(Char::isDigit) }, label = { Text("Narxi (UZS)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1.4f), singleLine = true)
                                    OutlinedTextField(item.quantity, { item.quantity = it.filter(Char::isDigit) }, label = { Text("Miqdori") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(0.7f), singleLine = true)
                                }
                            }
                        }
                    }
                    OutlinedButton(onClick = { if (products.size < 30) products.add(FinanceProductDraft()) }, modifier = Modifier.fillMaxWidth()) { Text("＋ Tovar qo‘shish") }
                    Text("SHARTLAR", color = Green, fontWeight = FontWeight.Bold)
                    OutlinedTextField(paymentDay, { paymentDay = it.filter(Char::isDigit).take(2) }, label = { Text("Har oy to‘lov kuni (1–28)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("3", "6", "12").forEach { month ->
                            OutlinedButton(onClick = { term = month }, colors = ButtonDefaults.outlinedButtonColors(contentColor = Green)) { Text("$month oy") }
                        }
                    }
                    val rate = when(term) { "3" -> 26; "6" -> 35; else -> if (incomeType == "informal") 50 else 42 }
                    val basePreview = products.sumOf { (it.price.toDoubleOrNull() ?: 0.0) * (it.quantity.toIntOrNull() ?: 0) }
                    val totalPreview = basePreview * (1 + rate / 100.0)
                    Text("Ustama: $rate%", color = Green, fontWeight = FontWeight.SemiBold)
                    Text("Jami: " + String.format("%,.0f", totalPreview) + " so‘m", color = Green, fontWeight = FontWeight.Bold)
                    Text("Oylik to‘lov: " + (if (term.toIntOrNull() != null) String.format("%,.0f", totalPreview / (term.toIntOrNull() ?: 1)) else "—") + " so‘m", color = PrimaryText)
                    Text("KAFIL (ixtiyoriy)", color = Green, fontWeight = FontWeight.Bold)
                    OutlinedTextField(guarantorName, { guarantorName = it }, label = { Text("Kafil F.I.Sh.") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(guarantorPhone, { guarantorPhone = it }, label = { Text("Kafil telefoni") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(guarantorPassport, { guarantorPassport = it }, label = { Text("Kafil pasporti") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    if (problem.isNotBlank()) Text(problem, color = Color.Red, fontSize = 12.sp)
                }
                Button(onClick = {
                    val cid = customerId.toIntOrNull()
                    val months = term.toIntOrNull()
                    val validProducts = products.all { it.name.trim().length >= 2 && it.category.isNotBlank() && it.supplier.isNotBlank() && (it.price.toDoubleOrNull() ?: 0.0) > 0 && (it.quantity.toIntOrNull() ?: 0) > 0 }
                    val creditLimitCheck = when(incomeType) { "budget" -> 25000000.0; "formal" -> 15000000.0; "pensioner" -> 10000000.0; else -> 4000000.0 }
                    val enteredBase = products.sumOf { (it.price.toDoubleOrNull() ?: 0.0) * (it.quantity.toIntOrNull() ?: 0) }
                    if (cid == null || months == null || months !in listOf(3, 6, 12) || !validProducts) {
                        problem = "Mijoz, ta’minotchi, kategoriya, katalog mahsuloti, narx, miqdor va 3/6/12 oylik muddatni tekshiring."
                    } else if ((paymentDay.toIntOrNull() ?: 0) !in 1..28) {
                        problem = "To‘lov kunini 1 dan 28 gacha tanlang."
                    } else if (enteredBase > creditLimitCheck) {
                        problem = "Tanlangan mijoz limiti oshib ketdi."
                    } else if (guarantorName.isNotBlank() && guarantorPhone.filter(Char::isDigit).length < 7) {
                        problem = "Kafil telefon raqamini to‘liq kiriting."
                    } else {
                        val productArray = JSONArray()
                        products.forEach { item ->
                            productArray.put(JSONObject().put("name", item.name.trim()).put("category", item.category.trim()).put("supplier", item.supplier.trim()).put("unit_price", item.price.toDouble()).put("quantity", item.quantity.toInt()))
                        }
                        val guarantors = JSONArray()
                        if (guarantorName.isNotBlank()) guarantors.put(JSONObject().put("full_name", guarantorName.trim()).put("phone", guarantorPhone.trim()).put("passport_number", guarantorPassport.trim()))
                        save(JSONObject().put("customer_id", cid).put("income_type", incomeType).put("term_months", months).put("payment_day", paymentDay.toInt()).put("products", productArray).put("guarantors", guarantors))
                    }
                }, modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Arizani yuborish") }
            }
        }
    }
}

@Composable
fun FinanceApplicationRows(raw: String, session: Session, changed: () -> Unit) {
    val arr = remember(raw) { JSONArray(raw) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var signingId by remember { mutableIntStateOf(0) }
    var signingStatus by remember { mutableStateOf("approved") }
    var showSignatureDialog by remember { mutableStateOf(false) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (arr.length() == 0) item { MessageCard("Hozircha arizalar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            val id = o.optInt("id")
            val status = o.text("status")
            val products = o.optJSONArray("products") ?: JSONArray()
            val schedule = o.optJSONArray("schedule") ?: JSONArray()
            val guarantors = o.optJSONArray("guarantors") ?: JSONArray()
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = CardSurface),
                shape = RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (darkMode.value) Color(0xFF34445C) else Color(0xFFE3E7E5)),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("MOLIYALASHTIRISH ARIZASI  •  #$id", color = SecondaryText, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(o.text("customer_name"), color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("TOVARLAR", color = Green, fontWeight = FontWeight.Bold)
                    for (j in 0 until products.length()) {
                        val p = products.getJSONObject(j)
                        Text(p.text("name") + " • " + p.optInt("quantity") + " dona")
                        Text("Ta’minotchi: " + p.text("supplier"))
                        Text("Narxi: " + String.format("%,.0f", p.optDouble("line_total")) + " so‘m")
                    }
                    Text("Tovarlar jami: " + String.format("%,.0f", o.optDouble("base_amount")) + " so‘m")
                    Text("Daromad turi: " + when(o.text("income_type")) { "budget" -> "Byudjet"; "formal" -> "Rasmiy"; "pensioner" -> "Pensioner"; else -> "Norasmiy" })
                    Text("Ustama: " + o.optDouble("markup_percent") + "%")
                    Text("Muddat: " + o.optInt("term_months") + " oy")
                    Text("JAMI: " + String.format("%,.0f", o.optDouble("total_amount")) + " so‘m", color = Green, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                    Text("Holat: " + when(status) { "approved" -> "Tasdiqlangan"; "rejected" -> "Rad etilgan"; else -> "Ko‘rib chiqilmoqda" }, color = if(status=="approved") Green else Color(0xFF9A6700), fontWeight = FontWeight.SemiBold)
                    if (guarantors.length() > 0) {
                        Text("KAFILLAR", color = Green, fontWeight = FontWeight.Bold)
                        for (j in 0 until guarantors.length()) {
                            val g = guarantors.getJSONObject(j)
                            Text(g.text("full_name") + " • " + g.text("phone"))
                        }
                    }
                    Text("GRAFIK", color = Green, fontWeight = FontWeight.Bold)
                    for (j in 0 until schedule.length()) {
                        val s = schedule.getJSONObject(j)
                        Text(s.optInt("number").toString() + ". " + s.text("due_date") + " — " + String.format("%,.0f", s.optDouble("amount")) + " so‘m")
                    }
                    Button(onClick = { shareFinancePdf(context, o) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("PDF qilib ulashish") }
                    if (status == "pending" && (session.role == "manager" || session.role == "admin")) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { signingId = id; signingStatus = "approved"; showSignatureDialog = true }, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("✍ Imzo + tasdiqlash") }
                            OutlinedButton(onClick = { signingId = id; signingStatus = "rejected"; showSignatureDialog = true }) { Text("Imzo + rad etish") }
                        }
                    }
                }
            }
        }
    }
    if (showSignatureDialog) {
        SignatureDialog(
            title = "Moliyalashtirish arizasi bo‘yicha imzo",
            onDismiss = { showSignatureDialog = false; signingId = 0 },
            onConfirm = { signature ->
                val id = signingId
                val status = signingStatus
                showSignatureDialog = false
                signingId = 0
                scope.launch {
                    try {
                        api("PATCH", "/finance-applications/$id/review", session.token,
                            JSONObject().put("status", status).put("signature_data", signature))
                        changed()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, e.message ?: "Arizani tasdiqlashda xato", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

private fun shareFinancePdf(context: android.content.Context, data: JSONObject) {
    try {
        val document = android.graphics.pdf.PdfDocument()
        val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = android.graphics.Color.BLACK }
        var y = 48f
        fun line(value: String, bold: Boolean = false) {
            paint.textSize = if (bold) 16f else 11f
            paint.isFakeBoldText = bold
            canvas.drawText(value.take(90), 40f, y, paint)
            y += if (bold) 28f else 20f
        }
        line("NEXUS CRM — TO‘LOV GRAFIGI", true)
        line("Ariza № " + data.optInt("id"))
        line("Mijoz: " + data.optString("customer_name"))
        line("Tovarlar jami: " + String.format("%,.0f", data.optDouble("base_amount")) + " so‘m")
        line("Ustama: " + data.optDouble("markup_percent") + "%")
        line("Muddat: " + data.optInt("term_months") + " oy")
        line("JAMI TO‘LOV: " + String.format("%,.0f", data.optDouble("total_amount")) + " so‘m", true)
        y += 12f
        line("TO‘LOV GRAFIGI", true)
        val schedule = data.optJSONArray("schedule") ?: JSONArray()
        for (i in 0 until schedule.length()) {
            val item = schedule.getJSONObject(i)
            line(item.optInt("number").toString() + ". " + item.optString("due_date") + " — " + String.format("%,.0f", item.optDouble("amount")) + " so‘m")
        }
        document.finishPage(page)
        val file = java.io.File(context.cacheDir, "NEXUS_Tolov_Grafigi_" + data.optInt("id") + ".pdf")
        file.outputStream().use { document.writeTo(it) }
        document.close()
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(intent, "To‘lov grafigini ulashish"))
    } catch (e: Exception) {
        android.widget.Toast.makeText(context, "PDF yaratishda xato: " + (e.message ?: ""), android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
fun ApplicationRows(raw: String, session: Session, changed: () -> Unit) {
    val arr = remember(raw) { JSONArray(raw) }
    val scope = rememberCoroutineScope()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (arr.length() == 0) item { MessageCard("Hozircha arizalar yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            val id = o.optInt("id")
            val status = o.text("status")
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                Column(Modifier.padding(13.dp)) {
                    Text("#" + id + " • " + o.text("title"), color = Green, fontWeight = FontWeight.Bold)
                    Text("Mijoz ID: " + o.optInt("customer_id"))
                    Text("Holat: " + status)
                    Text(o.text("description"), color = Color.Gray)
                    if (status == "pending" && (session.role == "manager" || session.role == "admin")) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                scope.launch {
                                    try {
                                        api("PATCH", "/applications/" + id + "/review", session.token, JSONObject().put("status", "approved"))
                                        changed()
                                    } catch (_: Exception) { }
                                }
                            }, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Tasdiqlash") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    try {
                                        api("PATCH", "/applications/" + id + "/review", session.token, JSONObject().put("status", "rejected"))
                                        changed()
                                    } catch (_: Exception) { }
                                }
                            }) { Text("Rad etish") }
                        }
                    }
                }
            }        }
    }
}

@Composable
fun EmployeeRows(raw: String, session: Session, changed: () -> Unit) {
    val arr = remember(raw) { JSONArray(raw) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (arr.length() == 0) item { MessageCard("Xodimlar topilmadi.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            val active = o.optBoolean("is_active", true)
            Card(Modifier.fillMaxWidth().clickable { selected = JSONObject(o.toString()) },
                colors = CardDefaults.cardColors(containerColor = CardSurface), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text(o.text("full_name"), color = Green, fontWeight = FontWeight.Bold)
                    Text("Login: " + o.text("username"))
                    Text("Rol: " + o.text("role"))
                    Text(if (active) "Holat: Faol" else "Holat: Arxivlangan",
                        color = if (active) Green else Color(0xFFB45309), fontWeight = FontWeight.SemiBold)
                    Text("Boshqarish uchun bosing", color = Color.Gray, fontSize = 11.sp)
                }
            }
        }
    }
    selected?.let { employee ->
        var name by remember(employee) { mutableStateOf(employee.text("full_name")) }
        var login by remember(employee) { mutableStateOf(employee.text("username")) }
        var role by remember(employee) { mutableStateOf(employee.text("role")) }
        var newPassword by remember(employee) { mutableStateOf("") }
        var busy by remember(employee) { mutableStateOf(false) }
        var localError by remember(employee) { mutableStateOf("") }
        val id = employee.optInt("id")
        val active = employee.optBoolean("is_active", true)
        AlertDialog(
            onDismissRequest = { if (!busy) selected = null },
            title = { Text("Xodimni boshqarish") },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    Text("Xodim ID: #$id", color = Color.Gray, fontSize = 12.sp)
                    OutlinedTextField(name, { name = it }, label = { Text("F.I.Sh.") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(login, { login = it }, label = { Text("Login") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("Lavozim", fontWeight = FontWeight.SemiBold)
                    listOf("operator", "manager", "admin").forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = role == item, onClick = { role = item })
                            Text(item)
                        }
                    }
                    Divider()
                    OutlinedTextField(newPassword, { newPassword = it },
                        label = { Text("Yangi parol (ixtiyoriy)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Parolni o‘zgartirmasangiz, maydonni bo‘sh qoldiring.", color = Color.Gray, fontSize = 11.sp)
                    if (localError.isNotBlank()) Text(localError, color = Color.Red, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(enabled = !busy, onClick = {
                        if (name.trim().length < 2 || login.trim().length < 3) localError = "F.I.Sh. va loginni tekshiring."
                        else if (newPassword.isNotBlank() && newPassword.length < 8) localError = "Yangi parol kamida 8 belgidan iborat bo‘lsin."
                        else {
                            busy = true
                            scope.launch {
                                try {
                                    api("PATCH", "/users/$id", session.token,
                                        JSONObject().put("full_name", name.trim()).put("username", login.trim()).put("role", role))
                                    if (newPassword.isNotBlank()) api("PATCH", "/users/$id/password", session.token,
                                        JSONObject().put("new_password", newPassword))
                                    selected = null
                                    changed()
                                } catch (e: Exception) {
                                    localError = e.message ?: "Saqlashda xato"
                                } finally { busy = false }
                            }
                        }
                    }) { Text(if (busy) "Saqlanmoqda..." else "Saqlash") }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                api("PATCH", "/users/$id/status?active=${!active}", session.token)
                                selected = null
                                changed()
                            } catch (e: Exception) {
                                localError = e.message ?: "Holatni o‘zgartirib bo‘lmadi"
                            } finally { busy = false }
                        }
                    }) { Text(if (active) "Arxivlash" else "Qayta faollashtirish", color = if (active) Color(0xFFB45309) else Green) }
                    TextButton(enabled = !busy, onClick = { selected = null }) { Text("Yopish") }
                }
            }
        )
    }
}

@Composable
fun AuditRows(raw: String) {
    val arr = remember(raw) { JSONArray(raw) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (arr.length() == 0) item { MessageCard("Audit yozuvlari yo‘q.") }
        items((0 until arr.length()).toList()) { i ->
            val o = arr.getJSONObject(i)
            MessageCard("#" + o.optInt("id") + " • " + o.text("action") + "\nXodim ID: " + o.optInt("user_id") + "\n" + o.text("details") + "\n" + o.text("created_at"))
        }
    }
}

@Composable
fun ReportRows(raw: String) {
    val obj = remember(raw) { JSONObject(raw) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ReportTile("Jami mijozlar", obj.optInt("customers"))
        ReportTile("Jami moliyalashtirish arizalari", obj.optInt("finance_applications"))
        ReportTile("Jarayonda", obj.optInt("pending_applications"))
        ReportTile("Tasdiqlangan", obj.optInt("approved_applications"))
        ReportTile("Rad etilgan", obj.optInt("rejected_applications"))
        ReportTile("Shartnomalar", obj.optInt("contracts"))
        ReportTile("Chiqim yozuvlari", obj.optInt("stock_outs"))
        ReportTile("Fakturalar", obj.optInt("invoices"))
        ReportTile("Tasdiqlangan savdolar", obj.optInt("approved_contracts"))
        ReportMoneyTile("Umumiy qilingan savdo", obj.optDouble("total_sales"))
        ReportMoneyTile("Tasdiqlangan chiqim tannarxi", obj.optDouble("approved_stock_amount"))
        ReportMoneyTile("Tasdiqlangan ta’minotchi fakturalari", obj.optDouble("approved_invoice_amount"))
    }
}

@Composable
fun ReportMoneyTile(label: String, value: Double) {
    Card(Modifier.fillMaxWidth().padding(bottom = 9.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
        Row(Modifier.fillMaxWidth().padding(17.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, modifier = Modifier.weight(1f))
            Text(String.format("%,.0f so‘m", value), color = Green, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
}

@Composable
fun ReportTile(label: String, value: Int) {
    Card(Modifier.fillMaxWidth().padding(bottom = 9.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
        Row(Modifier.fillMaxWidth().padding(17.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            Text(value.toString(), color = Green, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}

@Composable
fun CustomerForm(sessionToken: String, close: () -> Unit, save: (String, String, String, String, String, String, String, String, String, Boolean, Boolean) -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var offerAccepted by remember { mutableStateOf(false) }
    var personalDataConsent by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var birthDate by remember { mutableStateOf("") }
    var passportSeries by remember { mutableStateOf("") }
    var passportNumber by remember { mutableStateOf("") }
    var pinfl by remember { mutableStateOf("") }
    var photoData by remember { mutableStateOf("") }
    var incomeType by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var phoneLookupMessage by remember { mutableStateOf("") }
    var showCamera by remember { mutableStateOf(false) }
    var passportSeriesMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) showCamera = true else problem = "Kameradan foydalanish uchun ruxsat bering."
    }
    val names = listOf("Pasport", "Rozilik", "Yuz va aloqa", "Tekshirish")
    val series = normalizePassportSeries(passportSeries)
    val passportOk = series in listOf("AD", "AB", "AC", "AE", "AF") && passportNumber.matches(Regex("^\\d{7}$"))
    val parsedBirthDate = runCatching { java.time.LocalDate.parse(birthDate, java.time.format.DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT)) }.getOrNull()
    val dateOk = parsedBirthDate != null && !parsedBirthDate.isAfter(java.time.LocalDate.now())
    val ageYears = parsedBirthDate?.let { java.time.Period.between(it, java.time.LocalDate.now()).years } ?: -1
    val ageOk = ageYears in 18..70
    val pinflOk = pinfl.isBlank() || pinfl.matches(Regex("^\\d{14}$"))
    val nameOk = name.trim().length >= 2
    val phoneDigits = phone.filter(Char::isDigit)
    val phoneOk = phone.startsWith("+998") && phoneDigits.length == 12 && phoneDigits.startsWith("998") && phoneDigits.substring(3, 5) in listOf("99", "87", "88", "90", "91", "95", "70", "77", "92", "93", "94", "33")

    LaunchedEffect(phone) {
        val digits = phone.filter(Char::isDigit)
        if (digits.length >= 9) {
            kotlinx.coroutines.delay(650)
            try {
                val encoded = java.net.URLEncoder.encode(phone.trim(), "UTF-8")
                val found = JSONArray(api("GET", "/customers?phone=" + encoded, sessionToken))
                if (found.length() > 0) {
                    val saved = found.getJSONObject(0)
                    name = saved.text("full_name")
                    address = saved.text("address")
                    passportSeries = saved.text("passport_number").take(2)
                    passportNumber = saved.text("passport_number").drop(2)
                    birthDate = saved.text("birth_date").takeIf { it.length == 10 }?.let { it.substring(8,10)+"."+it.substring(5,7)+"."+it.substring(0,4) } ?: ""
                    pinfl = saved.text("pinfl")
                    incomeType = saved.text("income_type")
                    offerAccepted = saved.optBoolean("offer_accepted", false)
                    personalDataConsent = saved.optBoolean("personal_data_consent", false)
                    photoData = saved.text("photo_data")
                    phoneLookupMessage = "Avval ro‘yxatdan o‘tgan mijoz topildi. Ma’lumotlari avtomatik yuklandi."
                } else {
                    phoneLookupMessage = "Yangi telefon raqami. Mijoz ma’lumotlarini kiriting."
                }
            } catch (_: Exception) { phoneLookupMessage = "" }
        } else phoneLookupMessage = ""
    }

    Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF4F3FA)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(CardSurface).padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("‹", color = Green, fontSize = 32.sp, modifier = Modifier.clickable { if (step > 0) { step--; problem = "" } else close() })
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Yangi mijoz qo‘shish", color = PrimaryText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Anketani bosqichma-bosqich to‘ldiring", color = SecondaryText, fontSize = 12.sp)
                    }
                    Text("${step + 1}/4", color = Green, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(4) { i -> Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(8.dp)).background(if (i <= step) Green else Color(0xFFD9D9E2))) }
                    }
                    Text(names[step], color = PrimaryText, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when (step) {
                        0 -> {
                            Text("Ma’lumotlarni to‘ldiring", color = PrimaryText, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 18.dp))
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("PASPORT MA’LUMOTLARI", color = Green, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(12.dp))
                                    Box(Modifier.fillMaxWidth()) {
                                        OutlinedButton(onClick = { passportSeriesMenu = true }, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)) {
                                            Text(if (series.isBlank()) "Pasport seriyasini tanlang" else "Pasport seriyasi: $series")
                                        }
                                        DropdownMenu(expanded = passportSeriesMenu, onDismissRequest = { passportSeriesMenu = false }) {
                                            listOf("AD", "AB", "AC", "AE", "AF").forEach { option ->
                                                DropdownMenuItem(text = { Text(option) }, onClick = { passportSeries = option; passportSeriesMenu = false; problem = "" })
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedTextField(passportNumber, { passportNumber = it.filter(Char::isDigit).take(7); problem = "" }, label = { Text("Pasport raqami") }, placeholder = { Text("1234567") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedTextField(birthDate, { birthDate = it.filter { ch -> ch.isDigit() || ch == '.' }.take(10); problem = "" }, label = { Text("Tug‘ilgan kun, oy, yil") }, placeholder = { Text("KK.OO.YYYY") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedTextField(pinfl, { pinfl = it.filter(Char::isDigit).take(14); problem = "" }, label = { Text("JSHSHIR (ixtiyoriy, 14 raqam)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                                }
                            }
                            Text("Pasport ma’lumotlarini hujjat bilan solishtirib kiriting.", color = SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                        }
                        1 -> {
                            Text("Ommaviy oferta shartlari", color = PrimaryText, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 18.dp))
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("SHAXSGA DOIR MA’LUMOTLARNI ISHLOV BERISHGA ROZILIK", color = PrimaryText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(12.dp))
                                    Text("Ushbu rozilik bilan mijoz shaxsiy ma’lumotlarini kiritish, saqlash, tizimlashtirish va qonuniy maqsadlarda qayta ishlash shartlari bilan tanishganini tasdiqlaydi. Ma’lumotlar faqat mijozga tushuntirilgan maqsadlar doirasida ishlatilishi kerak.", color = PrimaryText, fontSize = 14.sp, lineHeight = 21.sp)
                                    Spacer(Modifier.height(16.dp))
                                    Row(verticalAlignment = Alignment.Top) {
                                        Checkbox(checked = offerAccepted, onCheckedChange = { offerAccepted = it; problem = "" })
                                        Text("Ommaviy oferta shartlari bilan tanishdim va roziman", color = PrimaryText, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                                    }
                                    Divider(color = Color(0xFFE5E5E5))
                                    Row(verticalAlignment = Alignment.Top) {
                                        Checkbox(checked = personalDataConsent, onCheckedChange = { personalDataConsent = it; problem = "" })
                                        Text("Shaxsga doir ma’lumotlarimni yig‘ish va qayta ishlashga roziman", color = PrimaryText, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                                    }
                                }
                            }
                            Text("Rozilik mijozga tushuntirilgandan keyingina belgilanadi.", color = SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                        }
                        2 -> {
                            Text("Mijoz ma’lumotlari", color = PrimaryText, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 18.dp))
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                                Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.size(142.dp).background(Color(0xFFE5F7EC), androidx.compose.foundation.shape.CircleShape).clickable {
                                        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) showCamera = true else cameraPermission.launch(android.Manifest.permission.CAMERA)
                                    }, contentAlignment = Alignment.Center) {
                                        if (photoData.isNotBlank()) {
                                            val preview = remember(photoData) { try { val bytes = Base64.decode(photoData, Base64.DEFAULT); android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) } catch (_: Exception) { null } }
                                            if (preview != null) Image(preview.asImageBitmap(), contentDescription = "Mijoz surati", modifier = Modifier.fillMaxSize().clip(androidx.compose.foundation.shape.CircleShape), contentScale = ContentScale.Crop) else Text("👤", fontSize = 58.sp)
                                        } else Text("👤", color = Green, fontSize = 66.sp)
                                    }
                                    Text(if (photoData.isBlank()) "Yuz rasmini olish uchun bosing" else "Surat olindi", color = Green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 12.dp))
                                    OutlinedTextField(name, { name = it; problem = "" }, label = { Text("Mijoz F.I.Sh.") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(phone, { raw ->
                                        val digits = raw.filter(Char::isDigit)
                                        val national = if (digits.startsWith("998")) digits.drop(3) else digits
                                        phone = if (national.isBlank()) "" else "+998" + national.take(9)
                                        problem = ""; phoneLookupMessage = ""
                                    }, label = { Text("Telefon raqami") }, placeholder = { Text("+998 90 123 45 67") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                                    if (phoneLookupMessage.isNotBlank()) Text(phoneLookupMessage, color = Green, fontSize = 12.sp)
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(address, { address = it }, label = { Text("Yashash manzili") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
                                    Text("MIJOZ DAROMAD TOIFASI", color = Green, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
                                    listOf("formal" to "Rasmiy daromad egasi", "budget" to "Byudjet xodimi", "pensioner" to "Pensioner", "informal" to "Norasmiy daromad egasi").forEach { option ->
                                        Row(Modifier.fillMaxWidth().clickable { incomeType = option.first }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(selected = incomeType == option.first, onClick = { incomeType = option.first })
                                            Text(option.second, color = PrimaryText, modifier = Modifier.padding(start = 6.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                            }
                        }
                        3 -> {
                            Text("Ma’lumotlarni tekshiring", color = PrimaryText, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 18.dp))
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("PASPORT", color = Green, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Text("${series}${passportNumber}", color = PrimaryText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Tug‘ilgan sana: $birthDate", color = PrimaryText, modifier = Modifier.padding(top = 6.dp))
                                    if (pinfl.isNotBlank()) Text("JSHSHIR: $pinfl", color = PrimaryText, modifier = Modifier.padding(top = 6.dp))
                                    Divider(Modifier.padding(vertical = 12.dp))
                                    Text("MIJOZ", color = Green, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Text(name, color = PrimaryText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    Text(phone, color = PrimaryText, modifier = Modifier.padding(top = 6.dp))
                                    Text(address.ifBlank { "Manzil kiritilmagan" }, color = SecondaryText, modifier = Modifier.padding(top = 6.dp))
                                    Text("Daromad toifasi: " + when(incomeType) { "formal" -> "Rasmiy"; "budget" -> "Byudjet"; "pensioner" -> "Pensioner"; "informal" -> "Norasmiy"; else -> "Tanlanmagan" }, color = PrimaryText, modifier = Modifier.padding(top = 6.dp))
                                    Text(if (photoData.isNotBlank()) "✓ Yuz surati biriktirilgan" else "⚠ Yuz surati olinmagan", color = if (photoData.isNotBlank()) Green else Color(0xFFB7791F), modifier = Modifier.padding(top = 12.dp))
                                    Text("✓ Oferta va shaxsiy ma’lumotlar roziligi tasdiqlangan", color = Green, modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                            Text("Saqlashdan oldin mijoz ma’lumotlarini yana bir marta tekshiring.", color = SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                        }
                    }
                    if (problem.isNotBlank()) Text(problem, color = Color(0xFFD32F2F), fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                    Spacer(Modifier.height(18.dp))
                }
                Row(Modifier.fillMaxWidth().background(CardSurface).padding(horizontal = 18.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (step > 0) OutlinedButton(onClick = { step--; problem = "" }, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(15.dp)) { Text("Orqaga", fontSize = 15.sp) }
                    Button(onClick = {
                        problem = when (step) {
                            0 -> when { !passportOk -> "Pasport seriyasini AD, AB, AC, AE yoki AF dan tanlang va 7 raqam kiriting."; !dateOk -> "Tug‘ilgan sanani to‘g‘ri kiriting. Kelajakdagi sana mumkin emas."; !ageOk -> "Shartnoma faqat 18 yoshdan 70 yoshgacha bo‘lgan mijozga rasmiylashtiriladi. Hozirgi yosh: $ageYears."; !pinflOk -> "JSHSHIR 14 ta raqam bo‘lishi kerak."; else -> "" }
                            1 -> if (!offerAccepted || !personalDataConsent) "Davom etish uchun ikkala rozilikni ham belgilang." else ""
                            2 -> when { !nameOk -> "Mijoz F.I.Sh. kamida 2 ta belgidan iborat bo‘lsin."; !phoneOk -> "Telefon +998 va ruxsat etilgan kodlardan biri bilan, 9 xonali milliy raqam bo‘lishi kerak."; incomeType.isBlank() -> "Mijoz daromad toifasini tanlang."; photoData.isBlank() -> "Davom etishdan oldin mijoz yuz rasmini oling."; else -> "" }
                            else -> ""
                        }
                        if (problem.isBlank()) { if (step < 3) step++ else save(name.trim(), phone.trim(), address.trim(), birthDate, series, passportNumber, pinfl, photoData, incomeType, offerAccepted, personalDataConsent) }
                    }, modifier = Modifier.weight(1.4f).height(54.dp), shape = RoundedCornerShape(15.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                        Text(if (step == 3) "✓  Saqlash" else "Davom etish  →", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    if (showCamera) {
        Dialog(onDismissRequest = { showCamera = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            CameraCaptureScreen(onClose = { showCamera = false }, onCaptured = { bitmap ->
                val scaled = Bitmap.createScaledBitmap(bitmap, minOf(bitmap.width, 720), minOf(bitmap.height, 720), true)
                val output = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, output)
                photoData = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                problem = ""
                showCamera = false
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
            })
        }
    }
}

@Composable
fun CameraCaptureScreen(
    onClose: () -> Unit,
    onCaptured: (Bitmap) -> Unit,
    requireLiveness: Boolean = false,
    useFrontCamera: Boolean = true
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var livenessMessage by remember { mutableStateOf("Yuzingizni doira ichiga joylashtiring") }
    var livenessPassed by remember { mutableStateOf(!requireLiveness) }
    var captureStarted by remember { mutableStateOf(false) }
    var captureError by remember { mutableStateOf("") }
    val analysisExecutor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    val controller = remember(requireLiveness, useFrontCamera) {
        androidx.camera.view.LifecycleCameraController(context).apply {
            cameraSelector = if (useFrontCamera) androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA else androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(
                androidx.camera.view.CameraController.IMAGE_CAPTURE or
                    (if (requireLiveness) androidx.camera.view.CameraController.IMAGE_ANALYSIS else 0)
            )
            if (requireLiveness) {
                setImageAnalysisBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            }
        }
    }
    val livenessAnalyzer = remember(requireLiveness, useFrontCamera) {
        if (requireLiveness) FaceLivenessAnalyzer(
            onProgress = { livenessMessage = it },
            onPassed = {
                livenessMessage = "Yuz aniqlandi. Surat avtomatik olinmoqda…"
                livenessPassed = true
            }
        ) else null
    }
    val capturePhoto = {
        if (!captureStarted) {
            captureStarted = true
            captureError = ""
            val photoFile = java.io.File(context.cacheDir, "face_login_${System.currentTimeMillis()}.jpg")
            val outputOptions = androidx.camera.core.ImageCapture.OutputFileOptions.Builder(photoFile).build()
            controller.takePicture(
                outputOptions,
                androidx.core.content.ContextCompat.getMainExecutor(context),
                object : androidx.camera.core.ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: androidx.camera.core.ImageCapture.OutputFileResults) {
                        val bitmap = android.graphics.BitmapFactory.decodeFile(photoFile.absolutePath)
                        photoFile.delete()
                        if (bitmap != null) onCaptured(bitmap)
                        else {
                            captureStarted = false
                            captureError = "Suratni o‘qib bo‘lmadi. Qayta urinib ko‘ring."
                        }
                    }
                    override fun onError(exception: androidx.camera.core.ImageCaptureException) {
                        photoFile.delete()
                        android.util.Log.e("MrpolatjanCRM", "Camera capture failed", exception)
                        captureStarted = false
                        captureError = "Kamera xatosi. Yuzingizni qayta joylashtiring."
                    }
                }
            )
        }
    }
    DisposableEffect(lifecycleOwner, controller, livenessAnalyzer, analysisExecutor) {
        controller.bindToLifecycle(lifecycleOwner)
        if (livenessAnalyzer != null) {
            controller.setImageAnalysisAnalyzer(analysisExecutor, livenessAnalyzer)
        }
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            livenessAnalyzer?.close()
            analysisExecutor.shutdown()
        }
    }
    LaunchedEffect(livenessPassed, requireLiveness) {
        if (requireLiveness && livenessPassed && !captureStarted) {
            kotlinx.coroutines.delay(250)
            capturePhoto()
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF18243D))) {
        AndroidView(
            factory = { ctx ->
                androidx.camera.view.PreviewView(ctx).apply {
                    this.controller = controller
                    scaleType = androidx.camera.view.PreviewView.ScaleType.FILL_CENTER
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", color = Color.White, fontSize = 34.sp, modifier = Modifier.clickable { onClose() })
                Spacer(Modifier.width(18.dp))
                Text(
                    if (requireLiveness) "Yuz orqali kirish" else if (useFrontCamera) "Rasmni tanlang" else "IMEI ni suratga oling",
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(290.dp).border(3.dp, Color.White, androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Spacer(Modifier.size(278.dp).border(1.dp, Color(0xFF8EB5FF), androidx.compose.foundation.shape.CircleShape))
            }
            Text(
                if (requireLiveness) livenessMessage else if (useFrontCamera) "Yuzingizni doira ichiga joylashtiring" else "Telefon qutisidagi IMEI yozuvini ramkaga yaqin va tiniq joylashtiring",
                color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 22.dp, vertical = 24.dp)
            )
            if (captureError.isNotBlank()) {
                Text(captureError, color = Color(0xFFFFB4AB), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
            }
            Spacer(Modifier.weight(1f))
            if (!requireLiveness) {
                Box(
                    Modifier.padding(bottom = 42.dp).size(82.dp)
                        .border(5.dp, Color.White, androidx.compose.foundation.shape.CircleShape)
                        .padding(7.dp)
                        .background(Green, androidx.compose.foundation.shape.CircleShape)
                        .clickable { capturePhoto() }
                )
            } else if (captureStarted) {
                CircularProgressIndicator(
                    Modifier.padding(bottom = 42.dp).size(48.dp),
                    color = Color.White,
                    strokeWidth = 4.dp
                )
            }
        }
    }
}
@Composable
fun ApplicationForm(close: () -> Unit, save: (Int, String, String) -> Unit) {
    var customerId by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Yangi ariza") },
        text = {
            Column {
                OutlinedTextField(customerId, { customerId = it.filter(Char::isDigit) }, label = { Text("Mijoz ID raqami") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(title, { title = it }, label = { Text("Ariza nomi") }, singleLine = true)
                OutlinedTextField(desc, { desc = it }, label = { Text("Izoh") })
            }
        },
        confirmButton = { TextButton(onClick = { val id = customerId.toIntOrNull(); if (id != null && title.trim().length >= 2) save(id, title.trim(), desc.trim()) }) { Text("Yuborish") } },
        dismissButton = { TextButton(onClick = close) { Text("Bekor qilish") } }
    )
}

@Composable
fun EmployeeForm(close: () -> Unit, save: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var login by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("operator") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Yangi xodim") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("F.I.Sh.") }, singleLine = true)
                OutlinedTextField(login, { login = it }, label = { Text("Login") }, singleLine = true)
                OutlinedTextField(password, { password = it }, label = { Text("Parol, kamida 8 belgi") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                Text("Lavozim")
                listOf("operator", "manager", "admin").forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = role == r, onClick = { role = r })
                        Text(r)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { if (name.trim().length >= 2 && login.trim().length >= 3 && password.length >= 8) save(name.trim(), login.trim(), password, role) }) { Text("Saqlash") } },
        dismissButton = { TextButton(onClick = close) { Text("Bekor qilish") } }
    )}

@Composable
fun SupplierManagementPage(raw: String, session: Session, changed: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val rows = remember(raw) { try { JSONArray(raw) } catch (_: Exception) { JSONArray() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Yangi ta’minotchi", color = Green, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(name, { name = it }, label = { Text("Ta’minotchi nomi") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(phone, { phone = it }, label = { Text("Telefon raqami") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(address, { address = it }, label = { Text("Manzil") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(enabled = !busy && name.trim().length >= 2, onClick = {
            busy = true
            scope.launch {
                try {
                    api("POST", "/suppliers", session.token, JSONObject().put("name", name.trim()).put("phone", phone.trim()).put("address", address.trim()))
                    name = ""; phone = ""; address = ""; message = "Ta’minotchi saqlandi"; changed()
                } catch (e: Exception) { message = e.message ?: "Saqlashda xatolik" }
                finally { busy = false }
            }
        }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text(if (busy) "Saqlanmoqda…" else "TA’MINOTCHI YARATISH") }
        if (message.isNotBlank()) Text(message, color = Green)
        Text("Mavjud ta’minotchilar", color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        if (rows.length() == 0) MessageCard("Hozircha ta’minotchi yaratilmagan.")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = CardSurface)) {
                Column(Modifier.padding(13.dp)) {
                    Text(row.optString("name"), color = Green, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    if (row.optString("phone").isNotBlank()) Text(row.optString("phone"))
                    if (row.optString("address").isNotBlank()) Text(row.optString("address"))
                }
            }
        }
    }
}
