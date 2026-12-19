package com.itszain.skydroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.itszain.skydroid.api.DecisionClient
import com.itszain.skydroid.api.SkyApiException
import com.itszain.skydroid.api.sanitizeApiKey
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.ui.CommandComposer
import com.itszain.skydroid.ui.ConfirmCard
import com.itszain.skydroid.ui.GhostButton
import com.itszain.skydroid.ui.GlassCard
import com.itszain.skydroid.ui.GradientButton
import com.itszain.skydroid.ui.Pill
import com.itszain.skydroid.ui.ResultCard
import com.itszain.skydroid.ui.SegmentedControl
import com.itszain.skydroid.ui.SettingSliderRow
import com.itszain.skydroid.ui.SettingSwitchRow
import com.itszain.skydroid.ui.SkyColors
import com.itszain.skydroid.ui.SkyGradientBrush
import com.itszain.skydroid.ui.SkyTheme
import com.itszain.skydroid.ui.StepsList
import com.itszain.skydroid.ui.TaskHeader
import com.itszain.skydroid.ui.VoiceBridge
import com.itszain.skydroid.ui.WaitingCard
import com.itszain.skydroid.ui.phaseColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * SkyDroid home: readiness checklist, voice/text command composer, live task card and settings.
 * All device work happens in the accessibility service; this screen only configures and starts tasks.
 */
class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var voice: VoiceBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        prefs = Prefs(this)
        voice = VoiceBridge(this)
        // Once the user has enabled the voice conversation, re-arm it whenever the app opens
        // (the accessibility service is in the same process and may connect just after us).
        if (prefs.voiceEnabled && prefs.handsFreeVoice && SkyCore.controller != null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            voice.start()
        }
        setContent {
            var refreshTick by remember { mutableStateOf(0) }
            var serviceEnabled by remember { mutableStateOf(Prefs.isAccessibilityServiceEnabled(this)) }
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        serviceEnabled = Prefs.isAccessibilityServiceEnabled(this@MainActivity)
                        refreshTick++
                    }
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            DisposableEffect(Unit) {
                onDispose { voice.destroy() }
            }
            SkyTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    HomeScreen(
                        prefs = prefs,
                        voice = voice,
                        serviceEnabled = serviceEnabled,
                        refreshTick = refreshTick,
                        onOpenAccessibility = { openAccessibilitySettings() },
                        onOpenPanel = { openPanel() },
                        onStartTask = { goal -> startTask(goal) }
                    )
                }
            }
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    private fun openPanel() {
        try {
            startActivity(
                Intent(this, PanelActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    putExtra(PanelActivity.EXTRA_MODE, PanelActivity.MODE_PANEL)
                }
            )
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun startTask(goal: String) {
        SkyCore.controller?.startTask(goal, initialDelayMs = 700L)
        // Let the agent work on the real app, not on SkyDroid's own home screen.
        // The voice service keeps listening independently so the user can add guidance.
        moveTaskToBack(true)
    }
}

@Composable
private fun HomeScreen(
    prefs: Prefs,
    voice: VoiceBridge,
    serviceEnabled: Boolean,
    refreshTick: Int,
    onOpenAccessibility: () -> Unit,
    onOpenPanel: () -> Unit,
    onStartTask: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by SkyCore.state.collectAsState()
    val serviceConnected by SkyCore.serviceConnected.collectAsState()

    // Re-arm the always-on voice conversation as soon as the accessibility service connects,
    // for users who already enabled it (prefs.voiceEnabled stays false until they start it once).
    LaunchedEffect(serviceConnected) {
        if (serviceConnected && prefs.voiceEnabled && prefs.handsFreeVoice &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !SkyCore.voice.value.listening
        ) {
            voice.start()
        }
    }

    var draft by rememberSaveable { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    var apiKeyDraft by remember(refreshTick) { mutableStateOf(prefs.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var validating by remember { mutableStateOf(false) }
    var validationOk by remember { mutableStateOf<Boolean?>(null) }
    var validationMsg by remember { mutableStateOf<String?>(null) }

    var textModelDraft by remember(refreshTick) { mutableStateOf(prefs.textModel) }
    var textModelSaved by remember { mutableStateOf(false) }

    var sttEngine by remember(refreshTick) { mutableStateOf(prefs.sttEngine) }
    var sttLanguage by remember(refreshTick) { mutableStateOf(prefs.sttLanguage) }
    var sttLiveModelDraft by remember(refreshTick) { mutableStateOf(prefs.sttLiveModel) }
    var sttFlashModelDraft by remember(refreshTick) { mutableStateOf(prefs.sttFlashModel) }
    var sttModelsSaved by remember { mutableStateOf(false) }

    var cursorMs by remember(refreshTick) { mutableStateOf(prefs.cursorDurationMs.toFloat()) }
    var maxSteps by remember(refreshTick) { mutableStateOf(prefs.maxSteps.toFloat()) }
    var confirmSensitive by remember(refreshTick) { mutableStateOf(prefs.confirmSensitive) }
    var reviewEveryStep by remember(refreshTick) { mutableStateOf(prefs.reviewEveryStep) }
    var voiceReplies by remember(refreshTick) { mutableStateOf(prefs.voiceReplies) }
    var handsFreeVoice by remember(refreshTick) { mutableStateOf(prefs.handsFreeVoice) }
    var eagerVoice by remember(refreshTick) { mutableStateOf(prefs.eagerVoice) }
    var showVoiceOrb by remember(refreshTick) { mutableStateOf(prefs.showVoiceOrb) }
    var showBubble by remember(refreshTick) { mutableStateOf(prefs.showBubble) }
    var patientMode by remember(refreshTick) { mutableStateOf(prefs.patientMode) }

    val canStart = serviceEnabled && SkyCore.controller != null && prefs.apiKey.isNotBlank()

    val submit: (String) -> Unit = submit@{ raw ->
        val goal = raw.trim()
        if (goal.isEmpty()) return@submit
        when {
            !serviceEnabled || SkyCore.controller == null -> {
                localError = "فعّل خدمة SkyDroid من إعدادات إمكانية الوصول أولاً."
            }
            prefs.apiKey.isBlank() -> {
                localError = "أضف مفتاح Gemini API أدناه ثم أعد المحاولة."
            }
            else -> {
                localError = null
                draft = ""
                onStartTask(goal)
            }
        }
    }

    val saveKey: () -> Unit = {
        val key = sanitizeApiKey(apiKeyDraft)
        if (key.isBlank()) {
            validationOk = false
            validationMsg = "أدخل مفتاح API أولاً."
        } else {
            apiKeyDraft = key
            prefs.apiKey = key
            validationOk = true
            validationMsg = "تم حفظ المفتاح مشفّراً على هذا الجهاز."
        }
    }

    val validateKey: () -> Unit = {
        val key = sanitizeApiKey(apiKeyDraft)
        if (key.isBlank()) {
            validationOk = false
            validationMsg = "أدخل مفتاح API أولاً."
        } else if (validating) {
            // already running
        } else {
            apiKeyDraft = key
            validating = true
            validationOk = null
            validationMsg = null
            scope.launch {
                try {
                    DecisionClient().validateKey(key, prefs.decisionModel)
                    prefs.apiKey = key
                    validationOk = true
                    validationMsg = "تم الاتصال بـ Gemini Decisions بنجاح، وحُفظ المفتاح."
                } catch (e: SkyApiException) {
                    validationOk = false
                    validationMsg = e.friendly
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    validationOk = false
                    validationMsg = t.message?.take(180) ?: "تعذّر التحقق من المفتاح. تحقق من الإنترنت."
                } finally {
                    validating = false
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(SkyColors.Bg0, SkyColors.Bg1, Color(0xFF070C1A))
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(top = 14.dp, bottom = 26.dp)
        ) {
            // ------------------------------------------------------------- hero
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(SkyGradientBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sky_mark),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(Modifier.width(13.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SkyDroid",
                        color = SkyColors.TextPri,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "وكيل جهازك الفوري — مدعوم بـ Gemini Decisions",
                        color = SkyColors.TextSec,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
                Pill(
                    text = "v${BuildConfig.VERSION_NAME}",
                    color = SkyColors.Violet
                )
            }

            Spacer(Modifier.height(16.dp))

            // -------------------------------------------------------- readiness
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = if (canStart) SkyColors.Green.copy(alpha = 0.4f) else SkyColors.Amber.copy(alpha = 0.45f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (canStart) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = if (canStart) SkyColors.Green else SkyColors.Amber,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (canStart) "كل شيء جاهز" else "خطوات التهيئة",
                        color = SkyColors.TextPri,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (serviceConnected) {
                        Pill(text = "الخدمة متصلة", color = SkyColors.Green)
                    }
                }
                Spacer(Modifier.height(12.dp))
                ReadinessRow(
                    title = "خدمة إمكانية الوصول",
                    subtitle = if (serviceEnabled) {
                        "مفعّلة — SkyDroid يستطيع قراءة الشاشة والتحكم بها."
                    } else {
                        "مطلوبة لقراءة الشاشة والنقر والكتابة. فعّلها من إعدادات إمكانية الوصول."
                    },
                    ok = serviceEnabled,
                    actionLabel = if (serviceEnabled) null else "تفعيل",
                    onAction = onOpenAccessibility
                )
                Spacer(Modifier.height(10.dp))
                ReadinessRow(
                    title = "مفتاح Gemini API",
                    subtitle = if (prefs.apiKey.isNotBlank()) {
                        "محفوظ ومشفّر على هذا الجهاز."
                    } else {
                        "أضف مفتاحك من Google AI Studio في قسم الإعدادات أدناه."
                    },
                    ok = prefs.apiKey.isNotBlank(),
                    actionLabel = null,
                    onAction = null
                )
            }

            Spacer(Modifier.height(14.dp))

            // ------------------------------------------------------------- task
            if (state.phase.isActive || state.phase.isTerminal) {
                when {
                    state.phase == AgentPhase.WAITING_CONFIRM && state.pending != null -> {
                        TaskHeader(state, showProgress = false)
                        Spacer(Modifier.height(10.dp))
                        StepsList(state.steps, maxItems = 3)
                        if (state.steps.isNotEmpty()) Spacer(Modifier.height(10.dp))
                        ConfirmCard(
                            pending = state.pending!!,
                            onConfirm = { SkyCore.controller?.confirmPending(true) },
                            onCancel = { SkyCore.controller?.confirmPending(false) }
                        )
                    }
                    state.phase == AgentPhase.WAITING_USER -> {
                        TaskHeader(state, showProgress = false)
                        Spacer(Modifier.height(10.dp))
                        StepsList(state.steps, maxItems = 3)
                        if (state.steps.isNotEmpty()) Spacer(Modifier.height(10.dp))
                        WaitingCard(
                            state = state,
                            onContinue = { reply -> SkyCore.controller?.continueAfterUser(reply) },
                            onStop = { SkyCore.controller?.stopTask() },
                            autoFocus = false
                        )
                    }
                    state.phase.isTerminal -> {
                        ResultCard(
                            state = state,
                            onRetry = { if (state.goal.isNotBlank()) onStartTask(state.goal) },
                            onDismiss = { SkyCore.controller?.dismissResult() },
                            dismissLabel = "إغلاق"
                        )
                    }
                    else -> {
                        val paused = state.phase == AgentPhase.PAUSED
                        TaskHeader(state, showProgress = true)
                        Spacer(Modifier.height(10.dp))
                        StepsList(state.steps, maxItems = 4)
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GhostButton(
                                text = if (paused) "استئناف" else "إيقاف مؤقت",
                                onClick = { SkyCore.controller?.togglePause() },
                                modifier = Modifier.weight(1f),
                                icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                height = 46.dp,
                                enabled = state.phase == AgentPhase.THINKING || state.phase == AgentPhase.ACTING || paused
                            )
                            Spacer(Modifier.width(8.dp))
                            GhostButton(
                                text = "إيقاف",
                                onClick = { SkyCore.controller?.stopTask() },
                                modifier = Modifier.weight(1f),
                                tint = SkyColors.Red,
                                icon = Icons.Rounded.Stop,
                                height = 46.dp
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        GhostButton(
                            text = "فتح اللوحة وإضافة توجيه",
                            onClick = onOpenPanel,
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.Rounded.Send,
                            height = 44.dp
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // --------------------------------------------------------- composer
            if (!state.phase.isActive) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, tint = SkyColors.Cyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = "ماذا تريد أن تفعل؟",
                            color = SkyColors.TextPri,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Pill(text = "صوت أو كتابة", color = SkyColors.Cyan)
                    }
                    Spacer(Modifier.height(12.dp))
                    CommandComposer(
                        draft = draft,
                        onDraftChange = {
                            draft = it
                            localError = null
                        },
                        voice = voice,
                        onSubmit = { submit(draft) },
                        enabled = true,
                        autoFocus = false,
                        submitLabel = if (state.phase.isTerminal) "مهمة جديدة" else "تشغيل المهمة",
                        showExamples = state.phase == AgentPhase.IDLE,
                        errorMessage = localError
                    )
                    if (!canStart) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "أكمل خطوات التهيئة أعلاه ليعمل التشغيل.",
                            color = SkyColors.Amber,
                            fontSize = 11.5.sp
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // --------------------------------------------------------- settings
            SectionTitle(icon = true, title = "الإعدادات", subtitle = "المفتاح والنموذج والسرعة والأمان")

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text("مفتاح Gemini API", color = SkyColors.TextPri, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "يُحفظ مشفّراً بواسطة Android Keystore ولا يُضمَّن داخل التطبيق.",
                    color = SkyColors.TextSec,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
                Spacer(Modifier.height(10.dp))
                ApiKeyField(
                    value = apiKeyDraft,
                    onValueChange = {
                        apiKeyDraft = it
                        validationMsg = null
                        validationOk = null
                    },
                    show = showKey,
                    onToggleShow = { showKey = !showKey }
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GhostButton(
                        text = if (validating) "جارٍ الاختبار…" else "اختبار الاتصال",
                        onClick = validateKey,
                        modifier = Modifier.weight(1f),
                        enabled = !validating,
                        icon = Icons.Rounded.Key,
                        height = 44.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    GhostButton(
                        text = "حفظ",
                        onClick = saveKey,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.CheckCircle,
                        height = 44.dp
                    )
                }
                val msg = validationMsg
                if (!msg.isNullOrBlank()) {
                    Spacer(Modifier.height(9.dp))
                    val color = when (validationOk) {
                        true -> SkyColors.Green
                        false -> SkyColors.Red
                        null -> SkyColors.TextSec
                    }
                    Text(msg, color = color, fontSize = 12.sp, lineHeight = 18.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey"))
                                )
                            } catch (_: Throwable) {
                                // ignore
                            }
                        }
                        .padding(vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = SkyColors.Cyan, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("احصل على مفتاح من Google AI Studio", color = SkyColors.Cyan, fontSize = 11.5.sp)
                }
            }

            Spacer(Modifier.height(12.dp))

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                SettingLabel("نموذج القرار", "القرارات السريعة التي تحرّك الجهاز (Decisions API)")
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    options = listOf(
                        Prefs.MODEL_DECISION_2 to "Decision 2",
                        Prefs.MODEL_DECISION_1 to "Decision 1"
                    ),
                    selected = prefs.decisionModel,
                    onSelect = { model ->
                        prefs.decisionModel = model
                        SkyCore.update { it.copy(decisionModel = model) }
                        validationMsg = null
                    }
                )
                Spacer(Modifier.height(14.dp))
                SettingLabel("نموذج الكتابة", "يُستخدم فقط لتجهيز النصوص عند الحاجة (Scribe)")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.weight(1f)) {
                        PlainTextField(
                            value = textModelDraft,
                            onValueChange = {
                                textModelDraft = it
                                textModelSaved = false
                            },
                            placeholder = Prefs.DEFAULT_TEXT_MODEL,
                            monospace = true
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GhostButton(
                        text = if (textModelSaved) "تم" else "حفظ",
                        onClick = {
                            prefs.textModel = textModelDraft
                            textModelDraft = prefs.textModel
                            textModelSaved = true
                        },
                        height = 42.dp,
                        enabled = textModelDraft.isNotBlank()
                    )
                }
                if (textModelSaved) {
                    Spacer(Modifier.height(6.dp))
                    Text("تم حفظ اسم النموذج.", color = SkyColors.Green, fontSize = 11.sp)
                }
                Spacer(Modifier.height(14.dp))
                SettingLabel("وضع السرعة", "الأسرع يقلل دقة الصورة وحجم الشجرة لاستجابة أقل من ثانية")
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    options = listOf(
                        Prefs.SPEED_DEFAULT to "افتراضي",
                        Prefs.SPEED_FASTEST to "الأسرع"
                    ),
                    selected = prefs.speedMode,
                    onSelect = { mode ->
                        prefs.speedMode = mode
                        SkyCore.update { it.copy(speedMode = mode) }
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                SettingLabel("تحويل الصوت لنص (STT)", "بث مباشر فائق السرعة مثل Freefall — يتحوّل تلقائياً إلى Flash VAD ثم أندرويد عند الحاجة")
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    options = listOf(
                        Prefs.STT_AUTO to "تلقائي Live",
                        Prefs.STT_GEMINI_FLASH to "Flash VAD",
                        Prefs.STT_ANDROID to "أندرويد"
                    ),
                    selected = sttEngine,
                    onSelect = { engine ->
                        sttEngine = engine
                        prefs.sttEngine = engine
                    }
                )
                Spacer(Modifier.height(12.dp))
                SettingLabel("لغة الصوت", "تلقائي يدعم العربية والإنجليزية معاً")
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    options = listOf(
                        Prefs.STT_LANG_AUTO to "تلقائي",
                        Prefs.STT_LANG_AR to "العربية",
                        Prefs.STT_LANG_EN to "English"
                    ),
                    selected = sttLanguage,
                    onSelect = { lang ->
                        sttLanguage = lang
                        prefs.sttLanguage = lang
                    }
                )
                Spacer(Modifier.height(12.dp))
                SettingLabel("نموذج البث المباشر (Live STT)", "الافتراضي: gemini-transcribe-live-1")
                Spacer(Modifier.height(6.dp))
                PlainTextField(
                    value = sttLiveModelDraft,
                    onValueChange = {
                        sttLiveModelDraft = it
                        sttModelsSaved = false
                    },
                    placeholder = Prefs.DEFAULT_STT_LIVE_MODEL,
                    monospace = true
                )
                Spacer(Modifier.height(10.dp))
                SettingLabel("نموذج البديل السريع (Flash VAD)", "الافتراضي: gemini-3.5-flash-lite")
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.weight(1f)) {
                        PlainTextField(
                            value = sttFlashModelDraft,
                            onValueChange = {
                                sttFlashModelDraft = it
                                sttModelsSaved = false
                            },
                            placeholder = Prefs.DEFAULT_STT_FLASH_MODEL,
                            monospace = true
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GhostButton(
                        text = if (sttModelsSaved) "تم" else "حفظ",
                        onClick = {
                            prefs.sttLiveModel = sttLiveModelDraft
                            prefs.sttFlashModel = sttFlashModelDraft
                            sttLiveModelDraft = prefs.sttLiveModel
                            sttFlashModelDraft = prefs.sttFlashModel
                            sttModelsSaved = true
                        },
                        height = 42.dp,
                        enabled = sttLiveModelDraft.isNotBlank() && sttFlashModelDraft.isNotBlank()
                    )
                }
                if (sttModelsSaved) {
                    Spacer(Modifier.height(6.dp))
                    Text("تم حفظ نماذج الصوت وتفعيلها فوراً.", color = SkyColors.Green, fontSize = 11.sp)
                }
            }

            Spacer(Modifier.height(12.dp))

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                SettingLabel("حركة المؤشر", "مدة انزلاق المؤشر المرئي إلى الهدف")
                SettingSliderRow(
                    title = "",
                    valueText = "${cursorMs.toInt()} ms",
                    value = cursorMs,
                    range = 60f..400f,
                    onValueChange = {
                        cursorMs = it
                        prefs.cursorDurationMs = it.toInt()
                    }
                )
                Spacer(Modifier.height(8.dp))
                SettingLabel("الحد الأقصى للخطوات", "يتوقف المساعد ويطلب مساعدتك عند بلوغه")
                SettingSliderRow(
                    title = "",
                    valueText = "${maxSteps.toInt()} خطوة",
                    value = maxSteps,
                    range = 5f..60f,
                    onValueChange = {
                        maxSteps = it
                        prefs.maxSteps = it.toInt()
                        SkyCore.update { st -> st.copy(maxSteps = it.toInt()) }
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = SkyColors.Green, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("الأمان والتحكم", color = SkyColors.TextPri, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "تأكيد الإجراءات الحساسة",
                    subtitle = "إرسال، حذف، دفع، مشاركة، تغيير إعدادات مهمة…",
                    checked = confirmSensitive,
                    onCheckedChange = {
                        confirmSensitive = it
                        prefs.confirmSensitive = it
                    }
                )
                SettingSwitchRow(
                    title = "مراجعة كل خطوة",
                    subtitle = "اطلب موافقتك قبل تنفيذ أي إجراء (أبطأ وأكثر أماناً).",
                    checked = reviewEveryStep,
                    onCheckedChange = {
                        reviewEveryStep = it
                        prefs.reviewEveryStep = it
                    }
                )
                SettingSwitchRow(
                    title = "ردود صوتية",
                    subtitle = "ينطق SkyDroid ملاحظات قصيرة عند التوقف والانتهاء وطلب المساعدة (ويمكنك مقاطعته بالكلام).",
                    checked = voiceReplies,
                    onCheckedChange = {
                        voiceReplies = it
                        prefs.voiceReplies = it
                    }
                )
                SettingSwitchRow(
                    title = "المحادثة الصوتية المستمرة",
                    subtitle = "بعد أول ضغطة على الميكروفون يبقى الاستماع فعّالاً بين المهام؛ أكمل كلامك أو قاطعني في أي وقت. أوقفه من زر الميكروفون.",
                    checked = handsFreeVoice,
                    onCheckedChange = {
                        handsFreeVoice = it
                        prefs.handsFreeVoice = it
                        if (!it) {
                            voice.stop()
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            voice.start()
                        }
                    }
                )
                SettingSwitchRow(
                    title = "ابدأ قبل نهاية الجملة",
                    subtitle = "مثل Freefall: بمجرد وضوح «افتح تويتر» يفتح التطبيق فوراً أثناء تحدثك، ثم يكمل بباقي الجملة كتوجيه.",
                    checked = eagerVoice,
                    onCheckedChange = {
                        eagerVoice = it
                        prefs.eagerVoice = it
                    }
                )
                SettingSwitchRow(
                    title = "الدائرة العائمة بالأسفل (بدون نقر)",
                    subtitle = "دائرة صغيرة غير قابلة للنقر أسفل الشاشة تعرض النص الذي تقوله مباشرة وتسمعك باستمرار دون الحاجة للضغط.",
                    checked = showVoiceOrb,
                    onCheckedChange = {
                        showVoiceOrb = it
                        prefs.showVoiceOrb = it
                    }
                )
                SettingSwitchRow(
                    title = "الفقاعة الجانبية الاختيارية",
                    subtitle = "زر SkyDroid عائم إضافي لفتح لوحة الكتابة يدوياً (معطّل افتراضياً للاكتفاء بالدائرة السفلية).",
                    checked = showBubble,
                    onCheckedChange = {
                        showBubble = it
                        prefs.showBubble = it
                    }
                )
                SettingSwitchRow(
                    title = "وضع الجهاز البطيء",
                    subtitle = "انتظار أطول بعد كل إجراء حتى تستقر الشاشة قبل التقاط الصورة التالية (للأجهزة القديمة والبطيئة).",
                    checked = patientMode,
                    onCheckedChange = {
                        patientMode = it
                        prefs.patientMode = it
                    }
                )
            }

            Spacer(Modifier.height(12.dp))

            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = SkyColors.Border
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Accessibility, contentDescription = null, tint = SkyColors.Violet, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("كيف يعمل؟", color = SkyColors.TextPri, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "SkyDroid يلتقط لقطة شاشة مضغوطة وشجرة عناصر إمكانية الوصول، ثم يسأل Gemini Decisions أسئلة مغلقة (الخطوة التالية، الهدف، المخاطر) في طلب واحد سريع. عند الحاجة لنص حر، يتولى نموذج الكتابة تجهيزه. تُنفَّذ الإجراءات عبر خدمة إمكانية الوصول، ويظهر مؤشر وحركات فوق الشاشة.",
                    color = SkyColors.TextSec,
                    fontSize = 12.sp,
                    lineHeight = 19.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "لا تُرسل كلمات المرور أو رموز التحقق أو أرقام البطاقات إلى Gemini، ولا يكتبها التطبيق نيابة عنك.",
                    color = SkyColors.Amber,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (serviceConnected) SkyColors.Green else SkyColors.TextDim)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = if (serviceConnected) "خدمة SkyDroid تعمل الآن" else "خدمة SkyDroid غير متصلة",
                    color = SkyColors.TextDim,
                    fontSize = 11.sp
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "its-zain-dev / skydroid",
                    color = SkyColors.TextDim,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "SkyDroid مشروع مستقل مستوحى من فكرة OpenAI Skydive، ويعمل على أندرويد عبر Gemini Decisions.",
                color = SkyColors.TextDim,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
        }
    }

}

@Composable
private fun ReadinessRow(
    title: String,
    subtitle: String,
    ok: Boolean,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(
                    if (ok) SkyColors.Green.copy(alpha = 0.14f)
                    else SkyColors.Amber.copy(alpha = 0.14f)
                )
                .border(
                    1.dp,
                    if (ok) SkyColors.Green.copy(alpha = 0.45f) else SkyColors.Amber.copy(alpha = 0.45f),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = if (ok) SkyColors.Green else SkyColors.Amber,
                modifier = Modifier.size(16.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = SkyColors.TextPri, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = SkyColors.TextSec, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(8.dp))
            GhostButton(
                text = actionLabel,
                onClick = onAction,
                height = 36.dp,
                icon = Icons.Rounded.Settings
            )
        }
    }
}

@Composable
private fun SectionTitle(icon: Boolean, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 9.dp)) {
        if (icon) {
            Box(
                modifier = Modifier
                    .size(4.dp, 18.dp)
                    .clip(RoundedCornerShape(50))
                    .background(SkyGradientBrush)
            )
            Spacer(Modifier.width(8.dp))
        }
        Column {
            Text(title, color = SkyColors.TextPri, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = SkyColors.TextDim, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun SettingLabel(title: String, subtitle: String) {
    if (title.isNotBlank()) {
        Text(title, color = SkyColors.TextPri, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
    }
    Text(subtitle, color = SkyColors.TextSec, fontSize = 11.5.sp, lineHeight = 16.sp)
}

@Composable
private fun ApiKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    show: Boolean,
    onToggleShow: () -> Unit
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(
            color = SkyColors.TextPri,
            fontSize = 13.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        ),
        cursorBrush = SolidColor(SkyColors.Cyan),
        singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x99070C1A))
                    .border(1.dp, SkyColors.Border, RoundedCornerShape(14.dp))
                    .padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text("AIza…", color = SkyColors.TextDim, fontSize = 13.sp)
                    }
                    inner()
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onToggleShow)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (show) "إخفاء" else "إظهار",
                        color = SkyColors.Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    )
}

@Composable
private fun PlainTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    monospace: Boolean = false
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(
            color = SkyColors.TextPri,
            fontSize = 13.sp,
            fontFamily = if (monospace) androidx.compose.ui.text.font.FontFamily.Monospace else null
        ),
        cursorBrush = SolidColor(SkyColors.Cyan),
        singleLine = true,
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x99070C1A))
                    .border(1.dp, SkyColors.Border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                if (value.isEmpty()) {
                    Text(placeholder, color = SkyColors.TextDim, fontSize = 12.5.sp)
                }
                inner()
            }
        }
    )
}
