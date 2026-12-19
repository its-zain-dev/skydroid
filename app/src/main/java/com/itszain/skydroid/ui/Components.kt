package com.itszain.skydroid.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.AgentUiState
import com.itszain.skydroid.core.PendingConfirmation
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.core.StepRecord
import kotlinx.coroutines.delay

// ---------------------------------------------------------------- palette helpers

fun phaseColor(phase: AgentPhase): Color = when (phase) {
    AgentPhase.THINKING, AgentPhase.ACTING -> SkyColors.Cyan
    AgentPhase.WAITING_CONFIRM, AgentPhase.WAITING_USER -> SkyColors.Amber
    AgentPhase.PAUSED -> SkyColors.Violet
    AgentPhase.COMPLETED -> SkyColors.Green
    AgentPhase.ERROR, AgentPhase.REFUSED -> SkyColors.Red
    AgentPhase.CANCELLED -> SkyColors.TextSec
    AgentPhase.IDLE -> SkyColors.TextDim
}

fun phaseLabel(phase: AgentPhase): String = when (phase) {
    AgentPhase.IDLE -> "جاهز"
    AgentPhase.THINKING -> "يستجيب"
    AgentPhase.ACTING -> "ينفّذ"
    AgentPhase.WAITING_CONFIRM -> "بانتظار التأكيد"
    AgentPhase.PAUSED -> "متوقف مؤقتاً"
    AgentPhase.WAITING_USER -> "بانتظار مساعدتك"
    AgentPhase.COMPLETED -> "اكتملت المهمة"
    AgentPhase.ERROR -> "حدث خطأ"
    AgentPhase.CANCELLED -> "أُوقفت المهمة"
    AgentPhase.REFUSED -> "إجراء مرفوض"
}

// ------------------------------------------------------------- basic building blocks

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    borderColor: Color = SkyColors.Border,
    borderBrush: Brush? = null,
    backgroundBrush: Brush = SkyCardBrush,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val base = modifier.clip(shape).background(backgroundBrush)
    val bordered = if (borderBrush != null) {
        base.border(1.dp, borderBrush, shape)
    } else {
        base.border(1.dp, borderColor, shape)
    }
    Column(modifier = bordered.padding(contentPadding), content = content)
}

@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 50.dp
) {
    val shape = RoundedCornerShape(16.dp)
    val bg: Brush = if (enabled) SkyGradientBrush else SolidColor(Color(0xFF232D4A))
    val fg = if (enabled) SkyColors.OnGradient else SkyColors.TextDim
    Row(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(text, color = fg, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = SkyColors.TextPri,
    icon: ImageVector? = null,
    height: Dp = 50.dp
) {
    val shape = RoundedCornerShape(16.dp)
    val fg = if (enabled) tint else tint.copy(alpha = 0.4f)
    Row(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(Color(0x14FFFFFF))
            .border(1.dp, fg.copy(alpha = 0.32f), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(text, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Pill(
    text: String,
    color: Color = SkyColors.Cyan,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun PhaseBadge(phase: AgentPhase) {
    val color = phaseColor(phase)
    Pill(text = phaseLabel(phase), color = color)
}

// ---------------------------------------------------------------- task visuals

@Composable
fun TaskHeader(state: AgentUiState, showProgress: Boolean = true, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PhaseBadge(state.phase)
            Spacer(Modifier.weight(1f))
            val lat = state.lastLatencyMs
            if (lat != null) {
                Pill(text = "⚡ $lat ms", color = SkyColors.Cyan)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = state.goal,
            color = SkyColors.TextPri,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 24.sp
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = state.statusLine,
                color = SkyColors.TextSec,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            if (state.step > 0) {
                Text(
                    text = "خطوة ${state.step}/${state.maxSteps}",
                    color = SkyColors.TextDim,
                    fontSize = 12.sp
                )
            }
        }
        if (showProgress && state.phase.isActive && state.phase != AgentPhase.WAITING_CONFIRM && state.phase != AgentPhase.WAITING_USER && state.phase != AgentPhase.PAUSED) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
                color = SkyColors.Cyan,
                trackColor = Color(0x22FFFFFF)
            )
        }
        if (state.guidance.isNotBlank() && state.phase.isActive) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "توجيهك: ${state.guidance}",
                color = SkyColors.Violet,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StepsList(steps: List<StepRecord>, modifier: Modifier = Modifier, maxItems: Int = 4) {
    if (steps.isEmpty()) return
    val visible = steps.takeLast(maxItems)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        visible.forEach { step -> StepRow(step) }
    }
}

@Composable
private fun StepRow(step: StepRecord) {
    val ok = step.outcome == "تم"
    val neutral = ok && step.changed == null
    val color = when {
        step.actionCode == "invalid" -> SkyColors.Red
        ok && step.changed == false -> SkyColors.Amber
        ok -> SkyColors.Green
        else -> SkyColors.Red
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x99070C1A))
            .border(1.dp, SkyColors.Border, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.16f))
                .border(1.dp, color.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (step.actionCode == "invalid") "!" else step.index.toString(),
                color = color,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            val detail = step.detail
            val line = buildString {
                append(step.label)
                if (!detail.isNullOrBlank() && detail != "-") {
                    append(" · ")
                    append(detail)
                }
            }
            Text(
                text = line,
                color = SkyColors.TextPri,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!ok && !neutral) {
                Text(
                    text = step.outcome,
                    color = color,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (step.apiMs > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${step.apiMs}ms",
                color = SkyColors.TextDim,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
fun ConfirmCard(
    pending: PendingConfirmation,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        borderColor = SkyColors.Amber.copy(alpha = 0.55f),
        backgroundBrush = Brush.verticalGradient(listOf(Color(0xF2262112), Color(0xF2121220)))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = SkyColors.Amber, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("تأكيد مطلوب", color = SkyColors.Amber, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        Text(pending.summary, color = SkyColors.TextPri, fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp)
        Spacer(Modifier.height(6.dp))
        Text(pending.detail, color = SkyColors.TextSec, fontSize = 13.sp, lineHeight = 20.sp)
        val typed = pending.typedText
        if (!typed.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SkyColors.SurfaceInset)
                    .border(1.dp, SkyColors.Border, RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                Text("«${typed.replace(Regex("\\s+"), " ").trim()}»", color = SkyColors.TextPri, fontSize = 13.5.sp, lineHeight = 21.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GradientButton(
                text = "تنفيذ",
                onClick = onConfirm,
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Check,
                height = 48.dp
            )
            Spacer(Modifier.width(10.dp))
            GhostButton(
                text = "إلغاء",
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                tint = SkyColors.Red,
                icon = Icons.Rounded.Close,
                height = 48.dp
            )
        }
    }
}

@Composable
fun WaitingCard(
    state: AgentUiState,
    onContinue: (String?) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false
) {
    var reply by rememberSaveable { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            delay(260)
            runCatching { focusRequester.requestFocus() }
        }
    }
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        borderColor = SkyColors.Amber.copy(alpha = 0.5f),
        backgroundBrush = Brush.verticalGradient(listOf(Color(0xF2221E14), Color(0xF2101426)))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = SkyColors.Amber, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = state.noticeTitle ?: "أحتاج مساعدتك",
                color = SkyColors.Amber,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.noticeMessage.orEmpty(),
            color = SkyColors.TextPri,
            fontSize = 13.5.sp,
            lineHeight = 21.sp
        )
        Spacer(Modifier.height(12.dp))
        BasicTextField(
            value = reply,
            onValueChange = { reply = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            textStyle = TextStyle(color = SkyColors.TextPri, fontSize = 14.sp),
            cursorBrush = SolidColor(SkyColors.Cyan),
            singleLine = true,
            decorationBox = { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x99070C1A))
                        .border(1.dp, SkyColors.Border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                ) {
                    if (reply.isEmpty()) {
                        Text("اكتب توجيهاً أو معلومات إضافية (اختياري)…", color = SkyColors.TextDim, fontSize = 13.sp)
                    }
                    inner()
                }
            }
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GradientButton(
                text = "متابعة",
                onClick = { onContinue(reply.trim().ifEmpty { null }) },
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.PlayArrow,
                height = 48.dp
            )
            Spacer(Modifier.width(10.dp))
            GhostButton(
                text = "إيقاف",
                onClick = onStop,
                tint = SkyColors.Red,
                icon = Icons.Rounded.Stop,
                height = 48.dp
            )
        }
    }
}

@Composable
fun ResultCard(
    state: AgentUiState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "إغلاق"
) {
    val color = phaseColor(state.phase)
    val icon: ImageVector = when (state.phase) {
        AgentPhase.COMPLETED -> Icons.Rounded.CheckCircle
        AgentPhase.REFUSED -> Icons.Rounded.Lock
        AgentPhase.ERROR -> Icons.Rounded.ErrorOutline
        AgentPhase.CANCELLED -> Icons.Rounded.Stop
        else -> Icons.Rounded.ErrorOutline
    }
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        borderColor = color.copy(alpha = 0.45f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(9.dp))
            Text(
                text = state.noticeTitle ?: phaseLabel(state.phase),
                color = color,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
        val msg = state.noticeMessage ?: state.errorMessage
        if (!msg.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(msg, color = SkyColors.TextPri, fontSize = 13.5.sp, lineHeight = 21.sp)
        }
        Spacer(Modifier.height(14.dp))
        val canRetry = state.goal.isNotBlank() && (state.phase == AgentPhase.ERROR || state.phase == AgentPhase.REFUSED || state.phase == AgentPhase.CANCELLED)
        if (canRetry) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GradientButton(
                    text = "إعادة المحاولة",
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Refresh,
                    height = 48.dp
                )
                Spacer(Modifier.width(10.dp))
                GhostButton(
                    text = dismissLabel,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Close,
                    height = 48.dp
                )
            }
        } else {
            GradientButton(
                text = dismissLabel,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.Check,
                height = 48.dp
            )
        }
    }
}

// -------------------------------------------------------------------- composer

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CommandComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    voice: VoiceBridge,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    autoFocus: Boolean = false,
    submitLabel: String = "تشغيل المهمة",
    showExamples: Boolean = true,
    errorMessage: String? = null
) {
    val context = LocalContext.current
    val voiceState by SkyCore.voice.collectAsState()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            delay(300)
            runCatching { focusRequester.requestFocus() }
        }
    }
    val micPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) {
            voice.start()
        } else {
            voice.fail("إذن الميكروفون مطلوب للأوامر الصوتية.")
        }
    }
    val onMicClick: () -> Unit = {
        if (voiceState.listening) {
            voice.stop()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voice.start()
        } else {
            permissionLauncher.launch(micPermissions)
        }
    }

    val transition = rememberInfiniteTransition(label = "micPulse")
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "micPulseValue"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        BasicTextField(
            value = draft,
            onValueChange = onDraftChange,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 170.dp).focusRequester(focusRequester),
            textStyle = TextStyle(color = SkyColors.TextPri, fontSize = 15.sp, lineHeight = 23.sp),
            cursorBrush = SolidColor(SkyColors.Cyan),
            decorationBox = { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0x99070C1A))
                        .border(
                            1.dp,
                            if (voiceState.listening) SkyColors.Cyan else SkyColors.Border,
                            RoundedCornerShape(18.dp)
                        )
                        .padding(14.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "ماذا تريد أن تفعل؟ مثال: افتح تويتر وانشر تغريدة جديدة",
                            color = SkyColors.TextDim,
                            fontSize = 14.sp,
                            lineHeight = 22.sp
                        )
                    }
                    inner()
                }
            }
        )

        if (voiceState.listening) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 9.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .alpha(pulse)
                        .clip(CircleShape)
                        .background(SkyColors.Cyan)
                )
                Spacer(Modifier.width(8.dp))
                val label = if (voiceState.backend.isNotBlank()) " (${voiceState.backend})" else ""
                Text(
                    text = if (voiceState.partial.isBlank()) "أستمع باستمرار$label… تحدّث دون نقر" else "أسمعك: ${voiceState.partial}",
                    color = SkyColors.TextPri,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (voiceState.eagerActive) {
            Text(
                text = "⚡ بدأت التنفيذ قبل نهاية جملتك — أكمل، وسأضيف باقي الطلب.",
                color = SkyColors.Green,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        ) {
            val micBrush: Brush = if (voiceState.listening) {
                Brush.linearGradient(listOf(SkyColors.Red, SkyColors.Amber))
            } else {
                SkyGradientBrush
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(micBrush)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onMicClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (voiceState.listening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = if (voiceState.listening) "إيقاف الاستماع" else "أمر صوتي",
                    tint = if (voiceState.listening) Color.White else SkyColors.OnGradient,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            GradientButton(
                text = submitLabel,
                onClick = onSubmit,
                enabled = enabled && draft.isNotBlank(),
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Send,
                height = 52.dp
            )
        }

        val err = errorMessage ?: voiceState.error
        if (!err.isNullOrBlank()) {
            Spacer(Modifier.height(9.dp))
            Text(err, color = SkyColors.Red, fontSize = 12.5.sp, lineHeight = 18.sp)
        } else if (!voiceState.listening && !voiceState.eagerActive) {
            Spacer(Modifier.height(9.dp))
            Text(
                text = "المحادثة الصوتية تعمل تلقائياً بدون نقر — الدائرة العائمة أسفل الشاشة تعرض كلامك فوراً وتنفّذ أوامر Freefall السريعة محلياً.",
                color = SkyColors.TextDim,
                fontSize = 11.5.sp,
                lineHeight = 17.sp
            )
        }

        if (showExamples && draft.isBlank() && !voiceState.listening) {
            val examples = listOf(
                "افتح الإعدادات وفعّل الوضع الداكن",
                "افتح تويتر وانشر تغريدة جديدة",
                "أرسل رسالة واتساب إلى سالم: سأتأخر قليلاً"
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            ) {
                examples.forEach { example ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x16FFFFFF))
                            .border(1.dp, SkyColors.Border, RoundedCornerShape(50))
                            .clickable(enabled = enabled) { onDraftChange(example) }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = example,
                            color = SkyColors.TextSec,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------- settings controls

@Composable
fun <T> SegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x99070C1A))
            .border(1.dp, SkyColors.Border, shape)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val itemShape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(itemShape)
                    .background(if (isSelected) SkyGradientBrush else SolidColor(Color.Transparent))
                    .clickable(role = Role.Tab) { onSelect(value) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (isSelected) SkyColors.OnGradient else SkyColors.TextSec,
                    fontSize = 12.5.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = SkyColors.TextPri, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = SkyColors.TextSec, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SkyColors.OnGradient,
                checkedTrackColor = SkyColors.Cyan,
                checkedBorderColor = SkyColors.Cyan,
                uncheckedThumbColor = SkyColors.TextSec,
                uncheckedTrackColor = Color(0xFF1D2744),
                uncheckedBorderColor = SkyColors.Border
            )
        )
    }
}

@Composable
fun SettingSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    startHint: String? = null,
    endHint: String? = null
) {
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = SkyColors.TextPri, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(valueText, color = SkyColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = SkyColors.Cyan,
                activeTrackColor = SkyColors.Cyan,
                inactiveTrackColor = Color(0xFF26314F)
            )
        )
        if (startHint != null || endHint != null) {
            Row(modifier = Modifier.fillMaxWidth()) {
                // RTL: the first child sits on the right, which is where the slider's minimum value is.
                if (startHint != null) Text(startHint, color = SkyColors.TextDim, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                if (endHint != null) Text(endHint, color = SkyColors.TextDim, fontSize = 11.sp)
            }
        }
    }
}
