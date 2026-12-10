package uz.nexus.crm

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class ScoreFactor(val title: String, val points: Int, val detail: String)

@Composable
fun ScoringPage(back: () -> Unit) {
    var customerName by remember { mutableStateOf("") }
    var customerRef by remember { mutableStateOf("") }
    var incomeText by remember { mutableStateOf("") }
    var debtText by remember { mutableStateOf("0") }
    var paymentText by remember { mutableStateOf("") }
    var employmentText by remember { mutableStateOf("0") }
    var lateText by remember { mutableStateOf("0") }
    var consent by remember { mutableStateOf(false) }
    var identityVerified by remember { mutableStateOf(false) }
    var calculated by remember { mutableStateOf(false) }

    val income = incomeText.toDoubleOrNull() ?: 0.0
    val debt = debtText.toDoubleOrNull() ?: 0.0
    val payment = paymentText.toDoubleOrNull() ?: 0.0
    val employment = employmentText.toIntOrNull() ?: 0
    val late = lateText.toIntOrNull() ?: 0
    val ratio = if (income > 0) (debt + payment) / income else 1.0

    val factors = listOf(
        ScoreFactor("Shaxsni tekshirish", if (identityVerified) 20 else 0,
            if (identityVerified) "Hujjatlar xodim tomonidan tekshirilgan" else "Tekshiruv hali tasdiqlanmagan"),
        ScoreFactor("Oylik to‘lov yuklamasi",
            when { ratio <= .25 -> 25; ratio <= .35 -> 20; ratio <= .45 -> 12; ratio <= .60 -> 5; else -> 0 },
            "Mavjud qarz va yangi to‘lov / daromad: ${(ratio * 100).toInt()}%"),
        ScoreFactor("Daromad", if (income > 0) 25 else 0,
            if (income > 0) "Daromad kiritildi; manbasi mustaqil tasdiqlanmagan" else "Ijobiy daromad kiritilmagan"),
        ScoreFactor("Ish staji", when { employment >= 24 -> 10; employment >= 6 -> 7; employment > 0 -> 3; else -> 0 },
            "Kiritilgan ish staji: $employment oy"),
        ScoreFactor("To‘lov intizomi", when { late == 0 -> 20; late <= 2 -> 12; late <= 5 -> 5; else -> 0 },
            "Oxirgi 12 oydagi kechikishlar: $late ta (mijoz bildirgan ma’lumot)")
    )
    val score = factors.sumOf { it.points }
    val darkGreen = Color(0xFF167A45)
    val pale = Color(0xFFF1F8F3)
    val ink = Color(0xFF18352A)

    Column(Modifier.fillMaxSize().background(pale).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("‹ Orqaga", color = darkGreen, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { back() }.padding(vertical = 4.dp))
        Text("Avtomatik skoring", color = darkGreen, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text("Mijoz ma’lumotlari asosida dastlabki baholash", color = Color.DarkGray, fontSize = 13.sp)

        Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Mijoz ma’lumotlari", color = ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                OutlinedTextField(customerName, { customerName = it; calculated = false }, label = { Text("F.I.Sh.") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(customerRef, { customerRef = it; calculated = false }, label = { Text("Ichki CRM mijoz ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(incomeText, { incomeText = it; calculated = false }, label = { Text("Oylik daromad (so‘m)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(debtText, { debtText = it; calculated = false }, label = { Text("Mavjud oylik kredit to‘lovi (so‘m)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(paymentText, { paymentText = it; calculated = false }, label = { Text("Yangi shartnoma oylik to‘lovi (so‘m)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(employmentText, { employmentText = it; calculated = false }, label = { Text("Ish staji (oy)") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(lateText, { lateText = it; calculated = false }, label = { Text("12 oy ichidagi kechikishlar soni") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = identityVerified, onCheckedChange = { identityVerified = it; calculated = false })
                    Text("Shaxsni tasdiqlovchi hujjat tekshirildi", color = ink, fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it; calculated = false })
                    Text("Mijoz skoring va ma’lumotlarni qayta ishlashga rozilik berdi", color = ink, fontSize = 12.sp)
                }
                Button(onClick = { calculated = true },
                    enabled = customerName.isNotBlank() && customerRef.isNotBlank() && incomeText.toDoubleOrNull() != null && paymentText.toDoubleOrNull() != null && consent,
                    modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = darkGreen),
                    shape = RoundedCornerShape(12.dp)) { Text("SKORINGNI HISOBLASH", fontWeight = FontWeight.Bold) }
                if (!consent) Text("Hisoblash uchun mijoz roziligini belgilang.", color = Color(0xFF9A4D00), fontSize = 12.sp)
            }
        }

        if (calculated) {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("2. Skoring natijasi", color = ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("$score / 100", color = darkGreen, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
                    Text(when { score >= 80 -> "Yuqori baho — mutaxassis ko‘rigi shart"; score >= 60 -> "Qo‘shimcha tekshiruv talab qilinadi"; else -> "Yuqori xavf — qo‘lda ko‘rib chiqish talab qilinadi" },
                        color = ink, fontWeight = FontWeight.SemiBold)
                    factors.forEach { factor ->
                        HorizontalDivider(color = Color(0xFFE3EAE5))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f)) {
                                Text(factor.title, color = ink, fontWeight = FontWeight.SemiBold)
                                Text(factor.detail, color = Color.DarkGray, fontSize = 11.sp)
                            }
                            Text("+${factor.points}", color = darkGreen, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text("Yakuniy qaror avtomatik qabul qilinmaydi. Barcha arizalar vakolatli xodim tomonidan ko‘rib chiqilishi kerak.", color = Color(0xFF8A4B00), fontSize = 12.sp)
                    Text("Kredit byurosi integratsiyasi: ulanmagan. Bu natija faqat kiritilgan ma’lumotlarga asoslangan sinov bahosidir.", color = Color.DarkGray, fontSize = 11.sp)
                }
            }
        }
        Text("Hozircha sinov hisobi: natija serverga saqlanmaydi va real kredit tarixini tekshirmaydi.", color = Color.Gray, fontSize = 11.sp)
    }
}
