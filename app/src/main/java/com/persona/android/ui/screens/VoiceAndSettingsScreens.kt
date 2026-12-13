package com.persona.android.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.persona.android.AppUiState
import com.persona.android.BuildConfig
import com.persona.android.model.ConnectionState
import com.persona.android.shader.ChromaticMeniscusOrb
import com.persona.android.ui.theme.LocalLumina

@Composable
fun VoiceScreen(
    state: AppUiState,
    onOpenDrawer: () -> Unit,
    onBackToChat: () -> Unit,
    onToggleVoiceTurn: () -> Unit,
    onStopAudio: () -> Unit
) {
    val lu = LocalLumina.current
    val rawReply = state.messages.lastOrNull { it.role == "assistant" }?.text.orEmpty()
    val lastReply = remember(rawReply, state.isStreaming) {
        com.persona.android.ui.components.MessageParser.stripSpokenTags(rawReply, isStreaming = state.isStreaming)
    }
    var orbPulse by remember { mutableIntStateOf(0) }

    val pulseTransition = rememberInfiniteTransition(label = "voicePulse")
    val ringScale by pulseTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringScale"
    )
    val ringAlpha by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 0.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Minimal top chrome matching ChatScreen
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0x18FFFFFF),
                border = BorderStroke(1.dp, Color(0x16FFFFFF)),
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onOpenDrawer)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val activeThreadTitle = remember(state.activeSessionId, state.webChats, state.activeCliSummary, state.isViewingCliSession) {
                    if (state.isViewingCliSession) {
                        state.activeCliSummary?.title?.takeIf { it.isNotBlank() }
                            ?: state.activeCliSummary?.project?.takeIf { it.isNotBlank() }
                    } else {
                        state.webChats.firstOrNull { it.sessionId == state.activeSessionId }?.title?.takeIf { it.isNotBlank() }
                    }
                }
                Text(
                    text = activeThreadTitle ?: state.agentDisplayName,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = state.voiceStatus ?: if (state.isRecording) "Listening — tap orb to send" else "Tap the orb to talk",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (state.isRecording) lu.accentCyan else lu.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = CircleShape,
                color = Color(0x18FFFFFF),
                border = BorderStroke(1.dp, Color(0x16FFFFFF)),
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onBackToChat)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, contentDescription = "Back to chat", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
        }

        // Large live WebGL-ported Chromatic Meniscus Orb with live recording halo
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(252.dp)
        ) {
            if (state.isRecording) {
                Box(
                    modifier = Modifier
                        .size(226.dp)
                        .scale(ringScale)
                        .clip(CircleShape)
                        .border(2.dp, lu.accentCyan.copy(alpha = ringAlpha), CircleShape)
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(220.dp)
                    .clip(CircleShape)
                    .clickable {
                        orbPulse++
                        onToggleVoiceTurn()
                    }
            ) {
                ChromaticMeniscusOrb(
                    prismState = state.prismState,
                    pulseSignal = orbPulse,
                    modifier = Modifier.size(210.dp)
                )
                Icon(
                    imageVector = if (state.isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = if (state.isRecording) "Stop recording" else "Start recording",
                    tint = if (state.isRecording) lu.danger else Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp)
        ) {
            if (lastReply.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xB80A0A10),
                    border = BorderStroke(1.dp, lu.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = lastReply,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = lu.soft,
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xCC0C0C12),
                border = BorderStroke(1.dp, lu.borderStrong),
                modifier = Modifier.clickable(onClick = onStopAudio)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = null, tint = lu.soft, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Stop playback", fontSize = 13.sp, color = lu.soft)
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    state: AppUiState,
    onOpenDrawer: () -> Unit,
    onBackToChat: () -> Unit,
    onToggleOled: (Boolean) -> Unit,
    onToggleSpeak: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onLogout: () -> Unit
) {
    val lu = LocalLumina.current
    val cardBg = if (state.oledBlack) Color(0xCC09090D) else Color(0xD617171F)

    val statusColor = when (state.connectionState) {
        ConnectionState.CONNECTED -> lu.success
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> lu.warn
        ConnectionState.DISCONNECTED, ConnectionState.AUTH_REQUIRED -> lu.danger
    }
    val statusLabel = when (state.connectionState) {
        ConnectionState.CONNECTED -> "Live synced"
        ConnectionState.CONNECTING -> "Connecting…"
        ConnectionState.RECONNECTING -> "Reconnecting…"
        ConnectionState.AUTH_REQUIRED -> "Sign in required"
        ConnectionState.DISCONNECTED -> "Offline"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0x18FFFFFF),
                border = BorderStroke(1.dp, Color(0x16FFFFFF)),
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onOpenDrawer)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Menu, contentDescription = "Menu", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Settings",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp,
                color = Color.White,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = CircleShape,
                color = Color(0x18FFFFFF),
                border = BorderStroke(1.dp, Color(0x16FFFFFF)),
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onBackToChat)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, contentDescription = "Done", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = cardBg,
            border = BorderStroke(1.dp, lu.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("INSTANCE", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = lu.muted)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = statusColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Text(statusLabel, fontSize = 11.sp, color = statusColor, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Text(
                    text = state.serverUrl,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${state.username.ifBlank { "user" }} (${state.role ?: "member"})",
                    fontSize = 12.5.sp,
                    color = lu.soft
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isWork = state.activeAuthProfile.equals("work", ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isWork) lu.accentWarm.copy(alpha = 0.16f) else Color(0x14FFFFFF),
                        border = BorderStroke(
                            1.dp,
                            if (isWork) lu.accentWarm.copy(alpha = 0.45f) else lu.border
                        )
                    ) {
                        Text(
                            text = if (isWork) "Profile: Work" else "Profile: Personal",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (isWork) lu.accentWarm else lu.soft,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0x14FFFFFF),
                        border = BorderStroke(1.dp, lu.border)
                    ) {
                        Text(
                            text = "Effort: ${state.activeEffortLevel.replaceFirstChar { it.uppercase() }}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = lu.soft,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (state.cliOnlineSessions.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = lu.success.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, lu.success.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = "${state.cliOnlineSessions.size} live",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = lu.success,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                if (!state.connectionDetail.isNullOrBlank()) {
                    Text(
                        text = state.connectionDetail,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.muted
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = cardBg,
            border = BorderStroke(1.dp, lu.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("OLED True Black", fontSize = 15.sp, color = Color.White)
                        Text("Pure #000000 surface behind the prism", fontSize = 12.sp, color = lu.muted)
                    }
                    Switch(checked = state.oledBlack, onCheckedChange = onToggleOled)
                }
                HorizontalDivider(color = lu.border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Speak replies automatically", fontSize = 15.sp, color = Color.White)
                        Text("Streams voice audio after every turn", fontSize = 12.sp, color = lu.muted)
                    }
                    Switch(checked = state.speakReplies, onCheckedChange = onToggleSpeak)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onReconnect,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, lu.borderStrong),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Text("Reconnect", color = Color.White)
            }
            Button(
                onClick = onLogout,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = lu.danger, contentColor = Color(0xFF0A0A10)),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Text("Sign out", fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(4.dp))

        Text(
            text = "Persona Android v${BuildConfig.VERSION_NAME}",
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            color = lu.muted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        )
    }
}
