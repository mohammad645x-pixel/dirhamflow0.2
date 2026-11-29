package com.personal.expenses

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.personal.expenses.data.ExpenseDao
import com.personal.expenses.parser.TxType
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.PBEKeySpec

/** Offline security and encrypted-backup primitives. */
object LocalSecurity {
    private const val PREFS = "dirhamflow_security_v1"
    private const val ITERATIONS = 180_000
    fun hasPin(c: Context) = c.getSharedPreferences(PREFS, 0).contains("hash")
    fun setPin(c: Context, pin: CharArray) {
        require(pin.size in 4..12 && pin.all(Char::isDigit))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val hash = derive(pin, salt)
        c.getSharedPreferences(PREFS, 0).edit().putString("salt", Base64.encodeToString(salt, 2)).putString("hash", Base64.encodeToString(hash, 2)).apply()
        pin.fill('\u0000')
    }
    fun verifyPin(c: Context, pin: CharArray): Boolean {
        val p = c.getSharedPreferences(PREFS, 0)
        val salt = p.getString("salt", null)?.let { Base64.decode(it, 2) } ?: return false
        val expected = p.getString("hash", null)?.let { Base64.decode(it, 2) } ?: return false
        val actual = derive(pin, salt); pin.fill('\u0000')
        return MessageDigest.isEqual(expected, actual)
    }
    private fun derive(pin: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin, salt, ITERATIONS, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
    fun encryptBackup(password: CharArray, data: ByteArray): ByteArray {
        require(password.size >= 10) { "كلمة المرور يجب ألا تقل عن 10 أحرف" }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes); val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded; spec.clearPassword()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(data); password.fill('\u0000'); key.fill(0)
        return "DFB1".toByteArray() + salt + iv + encrypted
    }
    fun decryptBackup(password: CharArray, blob: ByteArray): ByteArray {
        require(blob.size > 32 && String(blob.copyOfRange(0, 4)) == "DFB1") { "ملف النسخة الاحتياطية غير صالح" }
        val salt = blob.copyOfRange(4, 20); val iv = blob.copyOfRange(20, 32)
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded; spec.clearPassword()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(blob.copyOfRange(32, blob.size)); password.fill('\u0000'); key.fill(0); return plain
    }
}

@Composable
fun AdvancedToolsScreen(dao: ExpenseDao) {
    val context = LocalContext.current
    val allTransactions by dao.observeAllTransactions().collectAsState(initial = emptyList())
    var status by remember { mutableStateOf("التحليلات والحسابات محلية على الجهاز") }
    var target by remember { mutableStateOf(context.getSharedPreferences("dirhamflow_goals_v1", 0).getString("target", "") ?: "") }
    var saved by remember { mutableStateOf(context.getSharedPreferences("dirhamflow_goals_v1", 0).getString("saved", "0") ?: "0") }
    var pin by remember { mutableStateOf("") }
    var spent by remember { mutableDoubleStateOf(0.0) }; var income by remember { mutableDoubleStateOf(0.0) }
    var categories by remember { mutableStateOf<Map<String, Double>>(emptyMap()) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            val csv = buildString {
                append("id,type,amount,merchant,category,dateMillis\n")
                allTransactions.forEach { tx ->
                    val merchant = tx.merchant.replace("\"", "\"\"")
                    val category = tx.categoryName.replace("\"", "\"\"")
                    append("${tx.id},${tx.type},${tx.amount},\"$merchant\",\"$category\",${tx.dateMillis}\n")
                }
            }
            runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } }
                .onSuccess { status = "تم تصدير CSV بدون نصوص SMS" }
                .onFailure { status = "فشل التصدير: ${it.message}" }
        }
    }
    LaunchedEffect(Unit) {
        val cal = java.util.Calendar.getInstance().apply { set(java.util.Calendar.DAY_OF_MONTH,1); set(java.util.Calendar.HOUR_OF_DAY,0); set(java.util.Calendar.MINUTE,0); set(java.util.Calendar.SECOND,0); set(java.util.Calendar.MILLISECOND,0) }
        val start = cal.timeInMillis; val end = System.currentTimeMillis()
        val ex = dao.getTransactionsInRange(TxType.EXPENSE,start,end); val inc = dao.getTransactionsInRange(TxType.INCOME,start,end)
        spent = ex.sumOf { it.amount }; income = inc.sumOf { it.amount }; categories = ex.groupBy { it.categoryName }.mapValues { e -> e.value.sumOf { it.amount } }
    }
    Column(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("تحليلات الشهر", style = MaterialTheme.typography.titleLarge)
            Text("المصروف: ${"%.2f".format(spent)} AED"); Text("الدخل: ${"%.2f".format(income)} AED")
            Text("الصافي: ${"%.2f".format(income-spent)} AED")
            Text("نسبة الادخار: ${if(income>0) "%.1f".format(((income-spent)/income*100).coerceAtLeast(0.0)) else "—"}%")
            categories.entries.sortedByDescending { it.value }.take(6).forEach { Text("${it.key}: ${"%.2f".format(it.value)} AED") }
        } }
        Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("هدف الادخار", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(target,{target=it},label={Text("قيمة الهدف AED")}); OutlinedTextField(saved,{saved=it},label={Text("المبلغ المدخر AED")})
            Button(onClick={ val t=target.toDoubleOrNull(); val v=saved.toDoubleOrNull(); if(t!=null&&v!=null&&t>0&&v>=0){context.getSharedPreferences("dirhamflow_goals_v1",0).edit().putString("target",target).putString("saved",saved).apply();status="تم حفظ الهدف على الجهاز"}else status="تحقق من المبالغ" }) { Text("حفظ الهدف") }
            val progress=((saved.toDoubleOrNull()?:0.0)/(target.toDoubleOrNull()?:1.0)).toFloat().coerceIn(0f,1f)
            LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth()); Text("إنجاز الهدف: ${(progress*100).toInt()}%")
        } }
        Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("قفل PIN",style=MaterialTheme.typography.titleLarge); Text("رمز محلي من 4 إلى 12 رقماً. يتم حفظ بصمة مشتقة ومملحة بدلاً من الرمز نفسه.")
            OutlinedTextField(pin,{pin=it.filter(Char::isDigit).take(12)},label={Text("PIN جديد")},visualTransformation=PasswordVisualTransformation())
            Button(onClick={if(pin.length in 4..12){LocalSecurity.setPin(context,pin.toCharArray());pin="";status="تم إعداد PIN؛ سيُطلب عند فتح التطبيق لاحقاً"}else status="PIN يجب أن يكون 4–12 رقماً"}){Text("حفظ PIN")}
            Text(if(LocalSecurity.hasPin(context))"PIN مضبوط" else "PIN غير مضبوط")
        } }
        Card { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("التقارير والنسخ الاحتياطي",style=MaterialTheme.typography.titleLarge)
            Text("تصدير CSV للعمليات. لا يتم تضمين نصوص رسائل SMS.")
            Button(onClick = { exportLauncher.launch("DirhamFlow-transactions.csv") }) { Text("تصدير العمليات CSV") }
            Text("يوجد في LocalSecurity تشفير AES-256-GCM للبيانات الممررة إليه، لكن واجهة النسخ والاستعادة المشفرة لم تُربط بعد.")
        } }
        Text(status,color=MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun PinUnlockScreen(onUnlock: (String) -> Boolean) {
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("DirhamFlow", style = MaterialTheme.typography.headlineMedium)
        Text("أدخل رمز PIN لفتح التطبيق")
        OutlinedTextField(value, { value = it.filter(Char::isDigit).take(12); error = false }, label = { Text("PIN") }, visualTransformation = PasswordVisualTransformation())
        if (error) Text("الرمز غير صحيح", color = MaterialTheme.colorScheme.error)
        Button(onClick = { error = !onUnlock(value); value = "" }) { Text("فتح التطبيق") }
    }
}
