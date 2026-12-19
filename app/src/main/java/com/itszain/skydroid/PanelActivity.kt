package com.itszain.skydroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.AgentUiState
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.ui.CommandComposer
import com.itszain.skydroid.ui.ConfirmCard
import com.itszain.skydroid.ui.GhostButton
import com.itszain.skydroid.ui.ResultCard
import com.itszain.skydroid.ui.SkyColors
import com.itszain.skydroid.ui.SkyGradientBrush
import com.itszain.skydroid.ui.SkyTheme
import com.itszain.skydroid.ui.StepsList
import com.itszain.skydroid.ui.TaskHeader
import com.itszain.skydroid.ui.VoiceBridge
import com.itszain.skydroid.ui.WaitingCard

/**
 * Translucent bottom-sheet activity used for command input, live task view,
 * guidance, confirmation and blocked/error states. It is separate from MainActivity so the
 * soft keyboard and Compose text input behave reliably over any app.
 */
class PanelActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        SkyCore.requestPanel(intent.getStringExtra(EXTRA_MODE) ?: "panel")
        val startupPrefs = Prefs(this)
        if (startupPrefs.voiceEnabled && startupPrefs.handsFreeVoice && SkyCore.controller != null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            VoiceBridge(this).start()
        }
        setContent {
            val ctx = LocalContext.current
            val prefs = remember { Prefs(ctx) }
            val state by SkyCore.state.collectAsState()
            val mode by SkyCore.panelMode.collectAsState()
            var draft by rememberSaveable { mutableStateOf("") }
            var localError by remember { mutableStateOf<String?>(null) }
            val voice = remember { VoiceBridge(this@PanelActivity) }
            DisposableEffect(Unit) {
                onDispose { voice.destroy() }
            }

            val submitGoal: (String) -> Unit = submit@{ text ->
                val goal = text.trim()
                if (goal.isEmpty()) return@submit
                when {
                    !Prefs.isAccessibilityServiceEnabled(ctx) || SkyCore.controller == null ->
                        localError = "فعّل خدمة SkyDroid من إعدادات إمكانية الوصول أولاً."
                    prefs.apiKey.isBlank() ->
                        localError = "أضف مفتاح Gemini API من الشاشة الرئيسية لـ SkyDroid أولاً."
                    else -> {
                        localError = null
                        SkyCore.controller?.startTask(goal, initialDelayMs = 360L)
                        finish()
                    }
                }
            }

            SkyTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    PanelContent(
                        state = state,
                        mode = mode,
                        draft = draft,
                        onDraftChange = {
                            draft = it
                            localError = null
                        },
                        voice = voice,
                        localError = localError,
                        onSubmitDraft = { submitGoal(draft) },
                        onClose = { finish() },
                        onConfirm = { allow ->
                            SkyCore.controller?.confirmPending(allow)
                            finish()
                        },
                        onContinue = { reply ->
                            SkyCore.controller?.continueAfterUser(reply)
                            finish()
                        },
                        onStop = { SkyCore.controller?.stopTask() },
                        onRetry = {
                            SkyCore.controller?.retry()
                            finish()
                        },
                        onDismiss = {
                            SkyCore.controller?.dismissResult()
                            finish()
                        },
                        onGuidance = { text -> SkyCore.controller?.addGuidance(text) },
                        onPauseToggle = { SkyCore.controller?.togglePause() }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        SkyCore.requestPanel(intent.getStringExtra(EXTRA_MODE) ?: "panel")
    }

    override fun onStart() {
        super.onStart()
        SkyCore.setPanelVisible(true)
        SkyCore.controller?.onPanelVisibilityChanged(true)
    }

    override fun onStop() {
        SkyCore.setPanelVisible(false)
        SkyCore.controller?.onPanelVisibilityChanged(false)
        super.onStop()
    }

    override fun onDestroy() {
        SkyCore.setPanelVisible(false)
        SkyCore.controller?.onPanelDestroyed()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_PANEL = "panel"
        const val MODE_CONFIRM = "confirm"
        const val MODE_ATTENTION = "attention"
    }
}

@Composable
private fun PanelContent(
    state: AgentUiState,
    mode: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    voice: VoiceBridge,
    localError: String?,
    onSubmitDraft: () -> Unit,
    onClose: () -> Unit,
    onConfirm: (Boolean) -> Unit,
    onContinue: (String?) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onGuidance: (String) -> Unit,
    onPauseToggle: () -> Unit
) {
    val hasTask = state.goal.isNotBlank() || state.phase != AgentPhase.IDLE
    val pending = state.pending
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.50f).dp
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    Box(modifier = Modifier.fillMaxSize()) {
        // Light scrim: tapping outside the compact card closes it without blocking the whole view.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x44030812))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onClose() }
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .clip(sheetShape)
                .background(Brush.verticalGradient(listOf(Color(0xF0141D3A), Color(0xF0080D1C))))
                .border(
                    1.dp,
                    Brush.verticalGradient(listOf(Color(0x6658E1FF), Color(0x22FFFFFF))),
                    sheetShape
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* consume clicks so the scrim does not close the sheet */ }
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 12.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x55FFFFFF))
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(50))
                        .background(SkyGradientBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sky_mark),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("SkyDroid", color = SkyColors.TextPri, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = when {
                            !hasTask -> "تحكّم بجهازك بسرعة الفكرة"
                            state.phase == AgentPhase.THINKING || state.phase == AgentPhase.ACTING -> "المهمة جارية الآن"
                            state.phase == AgentPhase.WAITING_CONFIRM -> "بانتظار تأكيدك"
                            state.phase == AgentPhase.WAITING_USER -> "أحتاج مساعدتك"
                            state.phase.isTerminal -> "نتيجة المهمة"
                            else -> "لوحة المهمة"
                        },
                        color = SkyColors.TextSec,
                        fontSize = 11.5.sp
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "إغلاق اللوحة", tint = SkyColors.TextSec)
                }
            }
            Spacer(Modifier.height(6.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                if (!hasTask) {
                    CommandComposer(
                        draft = draft,
                        onDraftChange = onDraftChange,
                        voice = voice,
                        onSubmit = onSubmitDraft,
                        autoFocus = mode == PanelActivity.MODE_PANEL,
                        submitLabel = "تشغيل المهمة",
                        errorMessage = localError
                    )
                } else {
                    when {
                        state.phase == AgentPhase.WAITING_CONFIRM && pending != null -> {
                            TaskHeader(state, showProgress = false)
                            Spacer(Modifier.height(12.dp))
                            StepsList(state.steps, maxItems = 3)
                            if (state.steps.isNotEmpty()) Spacer(Modifier.height(12.dp))
                            ConfirmCard(
                                pending = pending,
                                onConfirm = { onConfirm(true) },
                                onCancel = { onConfirm(false) }
                            )
                        }
                        state.phase == AgentPhase.WAITING_USER -> {
                            TaskHeader(state, showProgress = false)
                            Spacer(Modifier.height(12.dp))
                            StepsList(state.steps, maxItems = 3)
                            if (state.steps.isNotEmpty()) Spacer(Modifier.height(12.dp))
                            WaitingCard(
                                state = state,
                                onContinue = onContinue,
                                onStop = onStop,
                                autoFocus = false
                            )
                        }
                        state.phase.isTerminal -> {
                            TaskHeader(state, showProgress = false)
                            Spacer(Modifier.height(12.dp))
                            StepsList(state.steps, maxItems = 4)
                            if (state.steps.isNotEmpty()) Spacer(Modifier.height(12.dp))
                            ResultCard(state = state, onRetry = onRetry, onDismiss = onDismiss)
                        }
                        else -> {
                            val paused = state.phase == AgentPhase.PAUSED
                            TaskHeader(state, showProgress = true)
                            Spacer(Modifier.height(12.dp))
                            StepsList(state.steps, maxItems = 4)
                            if (state.steps.isNotEmpty()) Spacer(Modifier.height(12.dp))
                            GuidanceInput(onGuidance)
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                GhostButton(
                                    text = if (paused) "استئناف" else "إيقاف مؤقت",
                                    onClick = onPauseToggle,
                                    modifier = Modifier.weight(1f),
                                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    height = 48.dp,
                                    enabled = state.phase == AgentPhase.THINKING || state.phase == AgentPhase.ACTING || paused
                                )
                                Spacer(Modifier.width(10.dp))
                                GhostButton(
                                    text = "إيقاف المهمة",
                                    onClick = onStop,
                                    modifier = Modifier.weight(1f),
                                    tint = SkyColors.Red,
                                    icon = Icons.Rounded.Stop,
                                    height = 48.dp
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun GuidanceInput(onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(color = SkyColors.TextPri, fontSize = 13.5.sp),
            cursorBrush = SolidColor(SkyColors.Cyan),
            singleLine = true,
            decorationBox = { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x99070C1A))
                        .border(1.dp, SkyColors.Border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = "أضف توجيهاً للمهمة الجارية…",
                            color = SkyColors.TextDim,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            }
        )
        Spacer(Modifier.width(8.dp))
        val canSend = text.isNotBlank()
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (canSend) SkyGradientBrush else SolidColor(Color(0xFF232D4A)))
                .clickable(enabled = canSend) {
                    onSend(text.trim())
                    text = ""
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Send,
                contentDescription = "إرسال التوجيه",
                tint = if (canSend) SkyColors.OnGradient else SkyColors.TextDim,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}
