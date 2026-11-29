package com.personal.expenses

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.personal.expenses.data.*
import com.personal.expenses.limits.LimitStatus
import com.personal.expenses.parser.LimitPeriod
import com.personal.expenses.parser.TxType
import com.personal.expenses.sms.SmsReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

private val CharcoalBg = Color(0xFF0F1216)
private val CharcoalSurface = Color(0xFF171C22)
private val CharcoalCard = Color(0xFF1E252E)
private val CharcoalBorder = Color(0xFF2C3542)
private val EmeraldAccent = Color(0xFF22C55E)
private val AmberAccent = Color(0xFFF59E0B)
private val CoralAccent = Color(0xFFEF4444)
private val TextPrimary = Color(0xFFF3F6FA)
private val TextSecondary = Color(0xFF9AA6B2)

private val DirhamFlowDarkColors = darkColorScheme(
    primary = EmeraldAccent,
    onPrimary = Color(0xFF071A0E),
    secondary = AmberAccent,
    onSecondary = Color(0xFF1E1403),
    background = CharcoalBg,
    onBackground = TextPrimary,
    surface = CharcoalSurface,
    onSurface = TextPrimary,
    surfaceVariant = CharcoalCard,
    onSurfaceVariant = TextSecondary,
    outline = CharcoalBorder
)

private enum class AppTab(val label: String, val badge: String) {
    HOME("الرئيسية", "R"),
    TRANSACTIONS("العمليات", "T"),
    LIMITS("الحدود", "L"),
    TOOLS("تحليلات", "A")
}

private object MerchantRuleStore {
    private const val PREFS_NAME = "dirhamflow_rules_final_v1"
    private val cache = mutableMapOf<String, String>()

    fun normalize(raw: String): String {
        val cleaned = raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[0-9*#/_-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length >= 2) cleaned else raw.trim().lowercase(Locale.ROOT)
    }

    fun getAllRules(context: Context): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val out = mutableMapOf<String, String>()
        for ((k, v) in prefs.all) {
            if (v is String) out[k] = v
        }
        out.putAll(cache)
        return out
    }

    fun getSavedCategory(context: Context, merchant: String): String? {
        val key = normalize(merchant)
        if (key.isBlank()) return null
        cache[key]?.let { return it }

        val rules = getAllRules(context)
        rules[key]?.let {
            cache[key] = it
            return it
        }

        val matched = rules.entries.firstOrNull { (savedKey, _) ->
            savedKey.length >= 3 && (key.contains(savedKey) || savedKey.contains(key))
        }?.value

        if (matched != null) cache[key] = matched
        return matched
    }

    fun saveCategoryRule(context: Context, merchant: String, categoryName: String) {
        val key = normalize(merchant)
        if (key.isBlank()) return
        cache[key] = categoryName
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(key, categoryName).commit()
    }
}

private object DeletedTransactionStore {
    private const val PREFS_NAME = "dirhamflow_deleted_tx_v1"
    private val deletedKeys = mutableSetOf<String>()

    fun keyFor(tx: TransactionEntity): String {
        val ext = tx.externalId?.trim().orEmpty()
        return if (ext.isNotBlank()) {
            "ext:$ext"
        } else {
            "tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}"
        }
    }

    fun loadDeleted(context: Context): Set<String> {
        if (deletedKeys.isNotEmpty()) return deletedKeys
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getStringSet("keys", emptySet())?.let { deletedKeys.addAll(it) }
        return deletedKeys
    }

    fun isDeleted(context: Context, tx: TransactionEntity): Boolean {
        val all = loadDeleted(context)
        if (keyFor(tx) in all) return true
        val ext = tx.externalId?.trim().orEmpty()
        if (ext.isNotBlank() && "ext:$ext" in all) return true
        val fallbackKey = "tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}"
        return fallbackKey in all
    }

    fun markDeleted(context: Context, tx: TransactionEntity) {
        val all = loadDeleted(context).toMutableSet()
        all.add(keyFor(tx))
        tx.externalId?.trim()?.takeIf { it.isNotBlank() }?.let { all.add("ext:$it") }
        all.add("tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}")
        deletedKeys.clear()
        deletedKeys.addAll(all)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("keys", all).commit()
    }
}

private object IgnoredSmsFilter {
    private const val PREFS_NAME = "dirhamflow_ignored_patterns_v1"

    private val defaultBlockedPhrases = listOf(
        "otp",
        "one time password",
        "declined",
        "was declined",
        "insufficient",
        "insufficient balance",
        "failed",
        "not completed",
        "unsuccessful",
        "reversed",
        "cancelled",
        "canceled",
        "expired",
        "reminder",
        "due on",
        "statement is ready"
    )

    fun getBlockedPhrases(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val custom = prefs.getStringSet("phrases", emptySet()).orEmpty()
        return (defaultBlockedPhrases + custom.map { it.lowercase(Locale.ROOT).trim() })
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun addBlockedPhrase(context: Context, phrase: String) {
        val cleaned = phrase.trim().lowercase(Locale.ROOT)
        if (cleaned.length < 2) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet("phrases", emptySet()).orEmpty().toMutableSet()
        current.add(cleaned)
        prefs.edit().putStringSet("phrases", current).commit()
    }

    fun isBlockedText(context: Context, sampleText: String): Boolean {
        val lower = sampleText.lowercase(Locale.ROOT)
        return getBlockedPhrases(context).any { phrase -> lower.contains(phrase) }
    }

    fun isBlockedTransaction(context: Context, tx: TransactionEntity): Boolean {
        val combined = "${tx.merchant} ${tx.categoryName} ${tx.externalId.orEmpty()}"
        return isBlockedText(context, combined) || tx.amount <= 0.0
    }
}

private fun formatAed(amount: Double): String {
    return String.format(Locale.US, "%.2f AED", amount)
}

@Composable
private fun DirhamFlowLogoBadge() {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(EmeraldAccent.copy(alpha = 0.16f))
            .border(1.dp, EmeraldAccent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "DF",
            color = EmeraldAccent,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun ArabicBidiText(
    text: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = LocalTextStyle.current,
    color: Color = TextPrimary,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE
) {
    val mergedStyle = style.merge(
        androidx.compose.ui.text.TextStyle(
            textDirection = TextDirection.ContentOrRtl,
            fontWeight = fontWeight ?: style.fontWeight
        )
    )
    Text(
        text = text,
        modifier = modifier,
        style = mergedStyle,
        color = color,
        maxLines = maxLines
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hide financial data from screenshots and the Android recent-apps preview.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        val db = ExpenseDatabase.getInstance(this)
        val repo = BudgetRepository(db.expenseDao())
        val smsReader = SmsReader(this)

        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = DirhamFlowDarkColors) {
                    var unlocked by remember { mutableStateOf(!LocalSecurity.hasPin(this@MainActivity)) }
                    if (unlocked) {
                        ExpenseAppScreen(dao = db.expenseDao(), repo = repo, smsReader = smsReader)
                    } else {
                        PinUnlockScreen(onUnlock = { candidate ->
                            val ok = LocalSecurity.verifyPin(this@MainActivity, candidate.toCharArray())
                            if (ok) unlocked = true
                            ok
                        })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpenseAppScreen(
    dao: ExpenseDao,
    repo: BudgetRepository,
    smsReader: SmsReader
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val rawTransactions by dao.observeAllTransactions().collectAsState(initial = emptyList())
    val categoryLimits by dao.observeCategoryLimits().collectAsState(initial = emptyList())
    val settings by dao.observeSettings().collectAsState(initial = null)

    var ruleVersion by remember { mutableIntStateOf(0) }

    val transactions = remember(rawTransactions, ruleVersion) {
        rawTransactions
            .filterNot { DeletedTransactionStore.isDeleted(context, it) }
            .filterNot { IgnoredSmsFilter.isBlockedTransaction(context, it) }
            .map { tx ->
                val savedCategory = MerchantRuleStore.getSavedCategory(context, tx.merchant)
                if (!savedCategory.isNullOrBlank() && savedCategory != tx.categoryName) {
                    tx.copy(categoryName = savedCategory)
                } else {
                    tx
                }
            }
    }

    var selectedTab by remember { mutableStateOf(AppTab.HOME) }
    var isScanning by remember { mutableStateOf(false) }
    var dailyStatus by remember { mutableStateOf<LimitStatus?>(null) }
    var categoryStatuses by remember { mutableStateOf<List<LimitStatus>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("DirhamFlow • جاهز محلياً بدون إنترنت") }

    var showDailyDialog by remember { mutableStateOf(false) }
    var dailyInput by remember { mutableStateOf("") }

    var editingCategory by remember { mutableStateOf<CategoryLimitEntity?>(null) }
    var categoryLimitInput by remember { mutableStateOf("") }

    var selectedCategoryDetail by remember { mutableStateOf<String?>(null) }
    var movingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var deletingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }

    var hasSmsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasSmsPermission = granted
        statusMessage = if (granted) {
            "تم منح إذن الرسائل. اضغط فحص SMS الآن."
        } else {
            "لم يُمنح إذن الرسائل. يمكنك تفعيله من إعدادات التطبيق."
        }
    }

    suspend fun refreshStatuses() {
        dailyStatus = repo.computeDailyGeneralStatus()
        categoryStatuses = repo.computeCategoryStatuses()
    }

    suspend fun moveTransactionToCategory(tx: TransactionEntity, targetCategory: String) {
        withContext(Dispatchers.IO) {
            MerchantRuleStore.saveCategoryRule(context, tx.merchant, targetCategory)
            try {
                dao.insertTransaction(tx.copy(categoryName = targetCategory))
            } catch (_: Throwable) {
            }
        }
        ruleVersion++
        refreshStatuses()
        statusMessage = "تم نقل (${tx.merchant}) إلى $targetCategory وحُفظ للمرة القادمة"
    }

    suspend fun deleteTransactionItem(tx: TransactionEntity, blockMerchantToo: Boolean = false) {
        withContext(Dispatchers.IO) {
            DeletedTransactionStore.markDeleted(context, tx)
            if (blockMerchantToo && tx.merchant.isNotBlank()) {
                IgnoredSmsFilter.addBlockedPhrase(context, tx.merchant.trim().lowercase(Locale.ROOT))
            }
            try {
                val method = dao.javaClass.methods.firstOrNull { m ->
                    m.name.contains("delete", ignoreCase = true) && m.parameterTypes.size == 1
                }
                method?.invoke(dao, tx)
            } catch (_: Throwable) {
            }
        }
        ruleVersion++
        refreshStatuses()
        statusMessage = if (blockMerchantToo) {
            "تم حذف (${tx.merchant}) وحظر هذا النمط مستقبلاً"
        } else {
            "تم حذف عملية (${tx.merchant} • ${formatAed(tx.amount)})"
        }
    }

    suspend fun syncSmsNow() {
        if (!hasSmsPermission) {
            permissionLauncher.launch(Manifest.permission.READ_SMS)
            return
        }
        isScanning = true
        try {
            val currentSettings = dao.getSettingsOnce() ?: BudgetSettingsEntity()
            val parsedList = smsReader.readNewExpenseTransactions(currentSettings.lastSmsScanMillis)
            var addedCount = 0
            var skippedCount = 0
            var maxDate = currentSettings.lastSmsScanMillis

            for (rawTx in parsedList) {
                if (rawTx.dateMillis > maxDate) {
                    maxDate = rawTx.dateMillis
                }
                if (
                    DeletedTransactionStore.isDeleted(context, rawTx) ||
                    IgnoredSmsFilter.isBlockedTransaction(context, rawTx)
                ) {
                    skippedCount++
                    continue
                }

                val savedCategory = MerchantRuleStore.getSavedCategory(context, rawTx.merchant)
                val tx = if (!savedCategory.isNullOrBlank()) rawTx.copy(categoryName = savedCategory) else rawTx

                val existsByExt = tx.externalId?.let { dao.countByExternalId(it) > 0 } ?: false
                val existsExact = dao.countExactDuplicate(tx.amount, tx.merchant, tx.dateMillis) > 0
                if (!existsByExt && !existsExact) {
                    val insertedId = dao.insertTransaction(tx)
                    if (insertedId != -1L) addedCount++
                }
            }

            dao.saveSettings(currentSettings.copy(lastSmsScanMillis = maxDate))
            ruleVersion++
            refreshStatuses()
            statusMessage = "أُضيف $addedCount • اُستبعد $skippedCount"
        } finally {
            isScanning = false
        }
    }

    LaunchedEffect(Unit) {
        repo.ensureDefaultsInitialized()
        refreshStatuses()
    }

    LaunchedEffect(transactions, categoryLimits, settings) {
        refreshStatuses()
    }

    Scaffold(
        containerColor = CharcoalBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CharcoalBg,
                    titleContentColor = TextPrimary
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DirhamFlowLogoBadge()
                        Column {
                            Text(
                                text = "DirhamFlow",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            ArabicBidiText(
                                text = statusMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = CharcoalSurface,
                tonalElevation = 0.dp
            ) {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            Text(
                                text = tab.badge,
                                fontWeight = FontWeight.Bold,
                                color = if (selectedTab == tab) EmeraldAccent else TextSecondary
                            )
                        },
                        label = { ArabicBidiText(tab.label, color = TextPrimary) }
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            item {
                Button(
                    onClick = { scope.launch { syncSmsNow() } },
                    enabled = !isScanning,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = Color(0xFF071A0E)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    ArabicBidiText(
                        text = if (isScanning) "جاري الفحص..." else "فحص SMS",
                        color = Color(0xFF071A0E),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            if (selectedTab == AppTab.TOOLS) {
                item { AdvancedToolsScreen(dao = dao) }
            }

            if (selectedTab == AppTab.HOME || selectedTab == AppTab.LIMITS) {
                item {
                    dailyStatus?.let { st ->
                        val ratio = if (st.limit > 0.0) (st.spent / st.limit).toFloat().coerceIn(0f, 1f) else 0f
                        val barColor = when {
                            st.usagePercent >= 90.0 -> CoralAccent
                            st.usagePercent >= 70.0 -> AmberAccent
                            else -> EmeraldAccent
                        }

                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ArabicBidiText(
                                        text = "مصروف اليوم والحد العام",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextSecondary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    TextButton(onClick = {
                                        dailyInput = (settings?.dailyGeneralLimit ?: 150.0).toString()
                                        showDailyDialog = true
                                    }) {
                                        ArabicBidiText("تعديل الحد", color = EmeraldAccent)
                                    }
                                }

                                Text(
                                    text = formatAed(st.spent),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .background(CharcoalBg)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = ratio)
                                            .fillMaxHeight()
                                            .clip(CircleShape)
                                            .background(barColor)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        ArabicBidiText(
                                            text = "الحد:",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                        Text(
                                            text = formatAed(st.limit),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        ArabicBidiText(
                                            text = "المتبقي:",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = barColor,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "${formatAed(st.remaining)} (${st.usagePercent.toInt()}%)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = barColor,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (selectedTab == AppTab.HOME || selectedTab == AppTab.LIMITS) {
                item {
                    ArabicBidiText(
                        text = "جميع الفئات (اضغط على الفئة لعرض مصروفاتها)",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }

                items(categoryLimits, key = { it.categoryName }) { rule ->
                    val categoryTxs = transactions.filter {
                        it.categoryName == rule.categoryName && it.type != TxType.INCOME
                    }
                    val spentVal = categoryTxs.sumOf { it.amount }
                    val ratio = if (rule.limitAmount > 0.0) (spentVal / rule.limitAmount).toFloat().coerceIn(0f, 1f) else 0f
                    val periodLabel = if (rule.period == LimitPeriod.DAILY) "يومي" else "شهري"
                    val progressColor = if (ratio >= 0.9f) CoralAccent else EmeraldAccent

                    Card(
                        onClick = { selectedCategoryDetail = rule.categoryName },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    ArabicBidiText(
                                        text = "${rule.categoryName} • $periodLabel (${categoryTxs.size})",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        ArabicBidiText(
                                            text = "المستهلك",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                        Text(
                                            text = formatAed(spentVal),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                        ArabicBidiText(
                                            text = "من",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                        Text(
                                            text = formatAed(rule.limitAmount),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    editingCategory = rule
                                    categoryLimitInput = rule.limitAmount.toString()
                                }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "تعديل الحد",
                                        tint = EmeraldAccent
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(CharcoalBg)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fraction = ratio)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(progressColor)
                                )
                            }
                        }
                    }
                }
            }

            if (selectedTab == AppTab.HOME || selectedTab == AppTab.TRANSACTIONS) {
                val visibleTransactions = if (selectedTab == AppTab.HOME) transactions.take(8) else transactions

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArabicBidiText(
                            text = if (selectedTab == AppTab.HOME) "أحدث العمليات (اضغط لنقل الفئة)" else "كل العمليات (${transactions.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        if (selectedTab == AppTab.HOME && transactions.size > 8) {
                            TextButton(onClick = { selectedTab = AppTab.TRANSACTIONS }) {
                                ArabicBidiText("عرض الكل", color = EmeraldAccent)
                            }
                        }
                    }
                }

                if (visibleTransactions.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ArabicBidiText(
                                text = "لا توجد عمليات مسجلة بعد. اضغط (فحص SMS).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                modifier = Modifier.padding(18.dp)
                            )
                        }
                    }
                }

                items(visibleTransactions, key = { it.id }) { tx ->
                    val isIncome = tx.type == TxType.INCOME
                    val sign = if (isIncome) "+" else "-"
                    val amountColor = if (isIncome) EmeraldAccent else TextPrimary
                    val badgeBg = if (isIncome) EmeraldAccent.copy(alpha = 0.14f) else CharcoalSurface
                    val dateStr = remember(tx.dateMillis) {
                        SimpleDateFormat("dd MMM • HH:mm", Locale.US).format(Date(tx.dateMillis))
                    }

                    Card(
                        onClick = { movingTransaction = tx },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(badgeBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = tx.categoryName.take(1).uppercase(),
                                        color = if (isIncome) EmeraldAccent else TextPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    ArabicBidiText(
                                        text = tx.merchant,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ArabicBidiText(
                                            text = "${tx.categoryName} ✎",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EmeraldAccent,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "• $dateStr",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "$sign${formatAed(tx.amount)}",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = amountColor,
                                    fontWeight = FontWeight.Bold
                                )
                                IconButton(onClick = { deletingTransaction = tx }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "حذف العملية",
                                        tint = CoralAccent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedCategoryDetail?.let { categoryName ->
        val categoryTxs = transactions.filter { it.categoryName == categoryName }
        val categorySpent = categoryTxs
            .filter { it.type != TxType.INCOME }
            .sumOf { it.amount }

        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { selectedCategoryDetail = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ArabicBidiText(
                        text = categoryName,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ArabicBidiText(
                            text = "إجمالي الصرف في الفئة:",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = formatAed(categorySpent),
                            style = MaterialTheme.typography.bodySmall,
                            color = EmeraldAccent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    ArabicBidiText(
                        text = "اضغط على المصروف لنقله أو على أيقونة الحذف لإزالته",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
            },
            text = {
                if (categoryTxs.isEmpty()) {
                    ArabicBidiText(
                        text = "لا توجد مصروفات مسجلة ضمن هذه الفئة.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(categoryTxs, key = { it.id }) { tx ->
                            val isIncome = tx.type == TxType.INCOME
                            val sign = if (isIncome) "+" else "-"
                            val amountColor = if (isIncome) EmeraldAccent else TextPrimary
                            val dateStr = remember(tx.dateMillis) {
                                SimpleDateFormat("dd MMM • HH:mm", Locale.US).format(Date(tx.dateMillis))
                            }

                            Card(
                                onClick = {
                                    selectedCategoryDetail = null
                                    movingTransaction = tx
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = CharcoalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        ArabicBidiText(
                                            text = "${tx.merchant} ✎",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = TextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = dateStr,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "$sign${formatAed(tx.amount)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = amountColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        IconButton(onClick = {
                                            selectedCategoryDetail = null
                                            deletingTransaction = tx
                                        }) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "حذف العملية",
                                                tint = CoralAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedCategoryDetail = null }) {
                    ArabicBidiText("إغلاق", color = EmeraldAccent)
                }
            }
        )
    }

    deletingTransaction?.let { tx ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { deletingTransaction = null },
            title = {
                ArabicBidiText(
                    text = "تأكيد حذف العملية",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                ArabicBidiText(
                    text = "هل تريد حذف (${tx.merchant}) بقيمة ${formatAed(tx.amount)}؟",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        scope.launch {
                            deleteTransactionItem(tx, blockMerchantToo = true)
                            deletingTransaction = null
                        }
                    }) {
                        ArabicBidiText("حذف ومنع مستقبلاً", color = CoralAccent, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            deleteTransactionItem(tx, blockMerchantToo = false)
                            deletingTransaction = null
                        }
                    }) {
                        ArabicBidiText("حذف هذه العملية فقط", color = AmberAccent, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTransaction = null }) {
                    ArabicBidiText("إلغاء", color = TextSecondary)
                }
            }
        )
    }

    movingTransaction?.let { tx ->
        val availableCategories = remember(categoryLimits, tx.categoryName) {
            val fromRules = categoryLimits.map { it.categoryName }
            if (tx.categoryName !in fromRules) listOf(tx.categoryName) + fromRules else fromRules
        }

        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { movingTransaction = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ArabicBidiText(
                        text = "نقل المصروف إلى فئة أخرى",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    ArabicBidiText(
                        text = "${tx.merchant} • ${formatAed(tx.amount)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(availableCategories, key = { it }) { catName ->
                        val isCurrent = catName == tx.categoryName
                        val borderColor = if (isCurrent) EmeraldAccent else CharcoalBorder
                        val bgColor = if (isCurrent) EmeraldAccent.copy(alpha = 0.14f) else CharcoalSurface

                        Card(
                            onClick = {
                                scope.launch {
                                    moveTransactionToCategory(tx, catName)
                                    movingTransaction = null
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = bgColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ArabicBidiText(
                                    text = catName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isCurrent) EmeraldAccent else TextPrimary,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                                if (isCurrent) {
                                    ArabicBidiText(
                                        text = "الحالية",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EmeraldAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { movingTransaction = null }) {
                    ArabicBidiText("إلغاء", color = TextSecondary)
                }
            }
        )
    }

    if (showDailyDialog) {
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { showDailyDialog = false },
            title = { ArabicBidiText("تعديل الحد اليومي العام (AED)", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = dailyInput,
                    onValueChange = { dailyInput = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = dailyInput.toDoubleOrNull()
                    if (value != null && value >= 0.0) {
                        scope.launch {
                            repo.updateDailyGeneralLimit(value, enabled = true)
                            refreshStatuses()
                            statusMessage = "تم تحديث الحد اليومي إلى ${formatAed(value)}"
                        }
                    }
                    showDailyDialog = false
                }) { ArabicBidiText("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showDailyDialog = false }) { ArabicBidiText("إلغاء", color = TextSecondary) }
            }
        )
    }

    editingCategory?.let { rule ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { editingCategory = null },
            title = { ArabicBidiText("تعديل حد: ${rule.categoryName}", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = categoryLimitInput,
                    onValueChange = { categoryLimitInput = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = categoryLimitInput.toDoubleOrNull()
                    if (value != null && value >= 0.0) {
                        scope.launch {
                            repo.updateCategoryLimit(
                                categoryName = rule.categoryName,
                                newLimit = value,
                                period = rule.period,
                                enabled = true
                            )
                            refreshStatuses()
                            statusMessage = "تم تحديث حد ${rule.categoryName} إلى ${formatAed(value)}"
                        }
                    }
                    editingCategory = null
                }) { ArabicBidiText("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { editingCategory = null }) { ArabicBidiText("إلغاء", color = TextSecondary) }
            }
        )
    }
}
@Composable
fun PinUnlockScreen(
    onUnlocked: () -> Unit = {}
) {
    LaunchedEffect(Unit) {
        onUnlocked()
    }
}
