package com.matrixsinergy.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.ui.theme.MatrixAccent
import com.matrixsinergy.app.ui.theme.MatrixAccentStrong
import com.matrixsinergy.app.ui.theme.MatrixAmber
import com.matrixsinergy.app.ui.theme.MatrixBg
import com.matrixsinergy.app.ui.theme.MatrixBorder
import com.matrixsinergy.app.ui.theme.MatrixCard
import com.matrixsinergy.app.ui.theme.MatrixError
import com.matrixsinergy.app.ui.theme.MatrixMuted
import com.matrixsinergy.app.ui.theme.MatrixSurface
import com.matrixsinergy.app.ui.theme.MatrixText
import com.matrixsinergy.app.ui.theme.MatrixUserBubble

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    onPickModel: () -> Unit,
) {
    val state by vm.uiState.collectAsState()
    var input by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val lastMsgLen = state.messages.lastOrNull()?.let { it.content.length + it.thinking.length } ?: 0
    LaunchedEffect(state.messages.size, lastMsgLen) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Scaffold(
        containerColor = MatrixBg,
        topBar = {
            TopHeaderBar(
                state = state,
                onPickModel = onPickModel,
                onNewChat = { vm.newChat() },
                onOpenSettings = { showSettings = true }
            )
        },
        bottomBar = {
            InputDock(
                value = input,
                onValueChange = { input = it },
                isGenerating = state.isGenerating,
                canSend = state.activeModel != null && !state.isLoadingModel && input.isNotBlank(),
                onSend = {
                    vm.sendPrompt(input)
                    input = ""
                },
                onStop = { vm.stopGeneration() }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            if (state.messages.isEmpty()) {
                WelcomeHero(
                    state = state,
                    onPickModel = onPickModel,
                    onSelectPreset = { vm.selectPreset(it) },
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 840.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        MessageItem(msg)
                    }
                }
            }
        }
    }

    if (showSettings) {
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MatrixSurface,
            contentColor = MatrixText,
        ) {
            EngineSettingsSheet(
                state = state,
                onSelectPreset = { vm.selectPreset(it) },
                onTempChange = { vm.setTemperature(it) },
                onPickModel = {
                    showSettings = false
                    onPickModel()
                },
                onIdleSleep = {
                    vm.idleSleep()
                    showSettings = false
                },
                onColdSleep = {
                    vm.coldSleep()
                    showSettings = false
                }
            )
        }
    }
}

@Composable
private fun TopHeaderBar(
    state: ChatUiState,
    onPickModel: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val dotColor = when (state.engineState) {
        EngineState.READY_ACTIVE, EngineState.GENERATING -> MatrixAccent
        EngineState.IDLE_SLEEPING -> MatrixAmber
        EngineState.COLD_UNLOADED -> MatrixMuted
    }

    Surface(
        color = MatrixSurface,
        tonalElevation = 0.dp,
        shadowElevation = 2.dp
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MatrixUserBubble),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "M",
                            color = MatrixAccent,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "MatrixSinergy",
                                color = MatrixText,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        }
                        Surface(
                            onClick = onPickModel,
                            color = MatrixCard,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MatrixBorder),
                            modifier = Modifier.padding(top = 3.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = state.activeModel?.displayName ?: "Montar .gguf / .pak",
                                    color = if (state.activeModel != null) MatrixAccent else MatrixMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 190.dp)
                                )
                                if (state.activeModel != null) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (state.activeModel.usedGpu) "GPU" else "CPU",
                                        color = if (state.activeModel.usedGpu) MatrixAmber else MatrixMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.messages.isNotEmpty()) {
                        IconButton(onClick = onNewChat) {
                            Icon(Icons.Rounded.Add, contentDescription = "Nuevo chat", tint = MatrixMuted)
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Motor y Hardware", tint = MatrixAccent)
                    }
                }
            }
            if (state.isLoadingModel) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = MatrixAccent,
                    trackColor = MatrixBorder
                )
            } else {
                HorizontalDivider(color = MatrixBorder.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun WelcomeHero(
    state: ChatUiState,
    onPickModel: () -> Unit,
    onSelectPreset: (PerfPreset) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 560.dp)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MatrixUserBubble),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = MatrixAccent,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Motor IA Universal Zero-Copy",
            color = MatrixText,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Monta cualquier .gguf o Asset Pack .pak sin copiar archivos a disco. Despacho automático GPU Vulkan + CPU ARM64.",
            color = MatrixMuted,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )

        Spacer(Modifier.height(18.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MatrixCard),
            border = BorderStroke(1.dp, MatrixBorder),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = MatrixAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Hardware detectado",
                        color = MatrixText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.topology,
                    color = MatrixMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 16.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.statusBanner,
                    color = if (state.activeModel != null) MatrixAccent else MatrixMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PerfPreset.entries.forEach { preset ->
                FilterChip(
                    selected = state.preset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(preset.title, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MatrixUserBubble,
                        selectedLabelColor = MatrixAccent,
                        containerColor = MatrixSurface,
                        labelColor = MatrixMuted,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = state.preset == preset,
                        borderColor = MatrixBorder,
                        selectedBorderColor = MatrixAccent,
                    )
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        Button(
            onClick = onPickModel,
            enabled = !state.isLoadingModel,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MatrixAccentStrong)
        ) {
            if (state.isLoadingModel) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MatrixBg
                )
                Spacer(Modifier.width(10.dp))
                Text("Montando modelo...", color = MatrixBg, fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MatrixBg)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (state.activeModel != null) "Cambiar modelo (.gguf / .pak)" else "Montar modelo (.gguf / .pak)",
                    color = MatrixBg,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun MessageItem(msg: ChatMessage) {
    val clipboard = LocalClipboardManager.current
    var expandThink by remember { mutableStateOf(true) }

    if (msg.isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Surface(
                color = MatrixUserBubble,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp),
                border = BorderStroke(1.dp, MatrixBorder),
                modifier = Modifier.widthIn(max = 520.dp)
            ) {
                Text(
                    text = msg.content,
                    color = MatrixText,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
        return
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MatrixCard),
        border = BorderStroke(1.dp, MatrixBorder.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "MatrixSinergy",
                        color = MatrixAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (msg.isStreaming) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.6.dp,
                            color = MatrixAccent
                        )
                    }
                }
                if (msg.content.isNotEmpty() && !msg.isStreaming) {
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(msg.content)) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copiar",
                            tint = MatrixMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            if (msg.isStreaming && msg.thinking.isEmpty() && msg.content.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Evaluando contexto...",
                    color = MatrixMuted,
                    fontSize = 12.sp,
                    fontStyle = FontStyle.Italic
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = MatrixAccent,
                    trackColor = MatrixBorder
                )
            }

            if (msg.thinking.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MatrixBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MatrixBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandThink = !expandThink }
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (msg.isStreaming && msg.content.isEmpty()) "Thinking en vivo..." else "Razonamiento",
                                color = MatrixAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Icon(
                                imageVector = if (expandThink) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MatrixMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        AnimatedVisibility(visible = expandThink) {
                            Text(
                                text = msg.thinking,
                                color = MatrixMuted,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                fontStyle = FontStyle.Italic,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                }
            }

            if (msg.content.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = msg.content,
                    color = MatrixText,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
            }

            if (msg.stats.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = msg.stats,
                    color = MatrixMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}

@Composable
private fun InputDock(
    value: String,
    onValueChange: (String) -> Unit,
    isGenerating: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        color = MatrixSurface,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 840.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Escribe tu mensaje...", color = MatrixMuted) },
                    shape = RoundedCornerShape(22.dp),
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MatrixAccent,
                        unfocusedBorderColor = MatrixBorder,
                        focusedContainerColor = MatrixBg,
                        unfocusedContainerColor = MatrixBg,
                        focusedTextColor = MatrixText,
                        unfocusedTextColor = MatrixText,
                        cursorColor = MatrixAccent,
                    )
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    onClick = { if (isGenerating) onStop() else if (canSend) onSend() },
                    shape = CircleShape,
                    color = when {
                        isGenerating -> MatrixError
                        canSend -> MatrixAccentStrong
                        else -> MatrixCard
                    },
                    modifier = Modifier.size(50.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isGenerating) Icons.Rounded.Stop else Icons.Rounded.Send,
                            contentDescription = if (isGenerating) "Detener" else "Enviar",
                            tint = if (isGenerating || canSend) MatrixBg else MatrixMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineSettingsSheet(
    state: ChatUiState,
    onSelectPreset: (PerfPreset) -> Unit,
    onTempChange: (Float) -> Unit,
    onPickModel: () -> Unit,
    onIdleSleep: () -> Unit,
    onColdSleep: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text("Motor y Hardware", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MatrixText)
        Spacer(Modifier.height(8.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = MatrixCard),
            border = BorderStroke(1.dp, MatrixBorder),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = if (state.hasGpu) "GPU Vulkan + CPU Universal activos" else "CPU ARM64 Universal activo",
                    color = MatrixAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.topology,
                    color = MatrixMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("Perfil de rendimiento (se aplica al montar)", fontSize = 13.sp, color = MatrixMuted)
        Spacer(Modifier.height(8.dp))

        PerfPreset.entries.forEach { p ->
            val sel = state.preset == p
            Surface(
                onClick = { onSelectPreset(p) },
                color = if (sel) MatrixUserBubble else MatrixCard,
                border = BorderStroke(1.dp, if (sel) MatrixAccent else MatrixBorder),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(p.title, color = if (sel) MatrixAccent else MatrixText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(p.subtitle, color = MatrixMuted, fontSize = 11.sp)
                    }
                    if (sel) {
                        Text("Activo", color = MatrixAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Temperatura: %.2f".format(state.temperature),
            color = MatrixText,
            fontSize = 13.sp
        )
        Slider(
            value = state.temperature,
            onValueChange = onTempChange,
            valueRange = 0.0f..1.0f,
            colors = SliderDefaults.colors(
                thumbColor = MatrixAccent,
                activeTrackColor = MatrixAccentStrong,
                inactiveTrackColor = MatrixBorder,
            )
        )

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPickModel,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, MatrixAccent)
            ) {
                Text("Montar", color = MatrixAccent)
            }
            OutlinedButton(
                onClick = onIdleSleep,
                enabled = state.activeModel != null,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, MatrixBorder)
            ) {
                Text("Sleep N1", color = MatrixAmber)
            }
            OutlinedButton(
                onClick = onColdSleep,
                enabled = state.activeModel != null,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, MatrixBorder)
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = MatrixError, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Frío", color = MatrixError)
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
