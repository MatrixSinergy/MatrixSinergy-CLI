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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.storage.LocalAssetPack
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
    onPickGgufToPack: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
) {
    val state by vm.uiState.collectAsState()
    var input by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showAssets by remember { mutableStateOf(false) }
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
                onOpenAssets = {
                    vm.refreshSystemStatus()
                    showAssets = true
                },
                onOpenSettings = {
                    vm.refreshSystemStatus()
                    showSettings = true
                }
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (state.isLoadingModel || state.isPackingAsset) {
                ProgressBannerCard(
                    title = if (state.isLoadingModel) "Montando Asset Zero-Copy" else "Creando Asset Pack (.pak 4KB)",
                    stage = if (state.isLoadingModel) state.loadStage else state.packStage,
                    progress = if (state.isLoadingModel) state.loadProgress else state.packProgress,
                    canCancel = state.isLoadingModel,
                    onCancel = { vm.cancelLoadOrGeneration() }
                )
            }

            if (state.messages.isEmpty()) {
                WelcomeHero(
                    state = state,
                    onPickModel = onPickModel,
                    onCreatePack = onPickGgufToPack,
                    onOpenAssets = {
                        vm.refreshSystemStatus()
                        showAssets = true
                    },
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
            AssetSettingsSheet(
                state = state,
                onSelectPreset = { vm.selectPreset(it) },
                onUpdateSettings = { vm.updateSettings(it) },
                onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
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

    if (showAssets) {
        ModalBottomSheet(
            onDismissRequest = { showAssets = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MatrixSurface,
            contentColor = MatrixText,
        ) {
            AssetPacksAndChatsSheet(
                state = state,
                onCreatePack = {
                    showAssets = false
                    onPickGgufToPack()
                },
                onMountPack = { pack ->
                    showAssets = false
                    vm.loadModelFromFile(pack.file)
                },
                onDeletePack = { vm.deleteAssetPack(it) }
            )
        }
    }
}

@Composable
private fun ProgressBannerCard(
    title: String,
    stage: String,
    progress: Float,
    canCancel: Boolean,
    onCancel: () -> Unit,
) {
    val pct = (progress.coerceIn(0f, 1f) * 100f).toInt()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 840.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        colors = CardDefaults.cardColors(containerColor = MatrixCard),
        border = BorderStroke(1.dp, MatrixAccent),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = MatrixAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "$pct%",
                    color = MatrixAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stage.ifBlank { "Procesando..." },
                color = MatrixMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                color = MatrixAccent,
                trackColor = MatrixBorder,
            )
            if (canCancel) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MatrixError),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Cancelar carga",
                        color = MatrixError,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun TopHeaderBar(
    state: ChatUiState,
    onPickModel: () -> Unit,
    onNewChat: () -> Unit,
    onOpenAssets: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val dotColor = when (state.engineState) {
        EngineState.READY_ACTIVE, EngineState.GENERATING -> MatrixAccent
        EngineState.IDLE_SLEEPING -> MatrixAmber
        EngineState.COLD_UNLOADED -> MatrixMuted
    }

    Surface(color = MatrixSurface, shadowElevation = 2.dp) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MatrixUserBubble),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("M", color = MatrixAccent, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("MatrixSinergy", color = MatrixText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            Spacer(Modifier.width(6.dp))
                            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.settings.enableThinking) "Think ON" else "Directo",
                                color = if (state.settings.enableThinking) MatrixAccent else MatrixMuted,
                                fontSize = 10.sp
                            )
                        }
                        Surface(
                            onClick = onPickModel,
                            color = MatrixCard,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MatrixBorder),
                            modifier = Modifier.padding(top = 3.dp)
                        ) {
                            Text(
                                text = state.activeModel?.displayName ?: "Montar Asset (.pak / .gguf)",
                                color = if (state.activeModel != null) MatrixAccent else MatrixMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp).widthIn(max = 190.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onOpenAssets) {
                        Icon(Icons.Rounded.Archive, contentDescription = "Asset Packs y Chats", tint = MatrixMuted)
                    }
                    if (state.messages.isNotEmpty()) {
                        IconButton(onClick = onNewChat) {
                            Icon(Icons.Rounded.Add, contentDescription = "Nuevo chat", tint = MatrixMuted)
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Ajustes Asset", tint = MatrixAccent)
                    }
                }
            }
            HorizontalDivider(color = MatrixBorder.copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun WelcomeHero(
    state: ChatUiState,
    onPickModel: () -> Unit,
    onCreatePack: () -> Unit,
    onOpenAssets: () -> Unit,
    onSelectPreset: (PerfPreset) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(MatrixUserBubble),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MatrixAccent, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text("Asset Engine Zero-Copy", color = MatrixText, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Perfil optimizado igual al CLI Termux (--no-repack · KV q4_0 · flash-attn · poll=0). Mínima RAM privada y cero Swap.",
            color = MatrixMuted,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )

        Spacer(Modifier.height(14.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MatrixCard),
            border = BorderStroke(1.dp, MatrixBorder),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = MatrixAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = state.ramSummary.ifBlank { "Recursos del sistema" },
                        color = MatrixText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(state.topology, color = MatrixMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.statusBanner,
                    color = if (state.activeModel != null) MatrixAccent else MatrixMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Memoria de conversación (contexto): ${state.settings.preset.subtitle}",
            color = MatrixMuted,
            fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PerfPreset.entries.forEach { preset ->
                FilterChip(
                    selected = state.settings.preset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(preset.title, fontSize = 12.sp, maxLines = 1, softWrap = false) },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MatrixUserBubble,
                        selectedLabelColor = MatrixAccent,
                        containerColor = MatrixSurface,
                        labelColor = MatrixMuted,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = state.settings.preset == preset,
                        borderColor = MatrixBorder,
                        selectedBorderColor = MatrixAccent,
                    )
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onPickModel,
            enabled = !state.isLoadingModel && !state.isPackingAsset,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MatrixAccentStrong)
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MatrixBg)
            Spacer(Modifier.width(8.dp))
            Text("Montar directo (.pak / .gguf)", color = MatrixBg, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onCreatePack,
            enabled = !state.isLoadingModel && !state.isPackingAsset,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MatrixAccent)
        ) {
            Icon(Icons.Rounded.Archive, contentDescription = null, tint = MatrixAccent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Crear Asset Pack (.gguf → .pak 4KB) y montar", color = MatrixAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        if (state.assetPacks.isNotEmpty() || state.savedChats.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenAssets,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MatrixBorder)
            ) {
                Text(
                    text = "Ver Asset Packs (${state.assetPacks.size}) · Chats (${state.savedChats.size})",
                    color = MatrixText,
                    fontSize = 12.sp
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
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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
                    Text("MatrixSinergy", color = MatrixAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (msg.isStreaming) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.6.dp, color = MatrixAccent)
                    }
                }
                if (msg.content.isNotEmpty() && !msg.isStreaming) {
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(msg.content)) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copiar", tint = MatrixMuted, modifier = Modifier.size(15.dp))
                    }
                }
            }

            if (msg.isStreaming && msg.thinking.isEmpty() && msg.content.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Evaluando contexto...", color = MatrixMuted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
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
                    modifier = Modifier.fillMaxWidth().clickable { expandThink = !expandThink }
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
                Text(text = msg.content, color = MatrixText, fontSize = 15.sp, lineHeight = 22.sp)
            }

            if (msg.stats.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(text = msg.stats, color = MatrixMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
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
    Surface(color = MatrixSurface, shadowElevation = 6.dp) {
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
private fun AssetSettingsSheet(
    state: ChatUiState,
    onSelectPreset: (PerfPreset) -> Unit,
    onUpdateSettings: ((EngineSettings) -> EngineSettings) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onPickModel: () -> Unit,
    onIdleSleep: () -> Unit,
    onColdSleep: () -> Unit,
) {
    val s = state.settings
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text("Ajustes compatibles con Asset", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MatrixText)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Motor bloqueado en zero-copy (--no-repack · KV q4_0 · flash-attn · poll=0) para máxima fluidez.",
            color = MatrixMuted,
            fontSize = 11.sp
        )

        Spacer(Modifier.height(12.dp))
        SettingSwitchRow(
            title = "Razonamiento (Thinking)",
            subtitle = "Activa/oculta el bloque <think> en vivo",
            checked = s.enableThinking,
            onCheckedChange = { on -> onUpdateSettings { it.copy(enableThinking = on) } }
        )

        Spacer(Modifier.height(8.dp))
        Text("Ventana de contexto (al montar)", color = MatrixMuted, fontSize = 12.sp)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PerfPreset.entries.forEach { preset ->
                FilterChip(
                    selected = s.preset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(preset.title, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        SliderRow("Temperatura", "%.2f".format(s.temperature), s.temperature, 0.0f..1.0f) { v ->
            onUpdateSettings { it.copy(temperature = v) }
        }
        SliderRow("Max Tokens", "${s.maxTokens}", s.maxTokens.toFloat(), 128f..2048f) { v ->
            onUpdateSettings { it.copy(maxTokens = (v.toInt() / 64) * 64) }
        }

        Spacer(Modifier.height(10.dp))
        // Supervivencia oficial Android (sin permisos falsos)
        Card(
            colors = CardDefaults.cardColors(containerColor = MatrixCard),
            border = BorderStroke(1.dp, MatrixBorder),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(12.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.batteryUnrestricted) "Batería: Sin restricciones" else "Supervivencia en segundo plano",
                        color = if (state.batteryUnrestricted) MatrixAccent else MatrixText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = state.ramSummary.ifBlank { "Evita que Android frene la CPU al generar" },
                        color = MatrixMuted,
                        fontSize = 11.sp
                    )
                }
                if (!state.batteryUnrestricted) {
                    OutlinedButton(
                        onClick = onRequestBatteryUnrestricted,
                        border = BorderStroke(1.dp, MatrixAccent),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = MatrixAccent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Activar", color = MatrixAccent, fontSize = 11.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPickModel, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, MatrixAccent)) {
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
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun AssetPacksAndChatsSheet(
    state: ChatUiState,
    onCreatePack: () -> Unit,
    onMountPack: (LocalAssetPack) -> Unit,
    onDeletePack: (LocalAssetPack) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text("Asset Packs (.pak 4KB en Android/data)", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = MatrixText)
        Spacer(Modifier.height(4.dp))
        Text(
            text = state.assetPackDirPath.ifBlank { "Android/data/com.matrixsinergy.app/files/assetpacks/" },
            color = MatrixMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        Spacer(Modifier.height(10.dp))

        Button(
            onClick = onCreatePack,
            enabled = !state.isPackingAsset && !state.isLoadingModel,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MatrixAccentStrong),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(Icons.Rounded.Archive, contentDescription = null, tint = MatrixBg)
            Spacer(Modifier.width(8.dp))
            Text("Crear .pak (4KB) desde .gguf y montar", color = MatrixBg, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(10.dp))
        if (state.assetPacks.isEmpty()) {
            Text(
                text = "Aún no hay Asset Packs creados. Al pulsar arriba se genera un .pak alineado a 4KB dentro de Android/data/com.matrixsinergy.app/files/assetpacks/ y se monta automáticamente.",
                color = MatrixMuted,
                fontSize = 12.sp
            )
        } else {
            state.assetPacks.forEach { pack ->
                Surface(
                    onClick = { onMountPack(pack) },
                    color = MatrixCard,
                    border = BorderStroke(1.dp, MatrixBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(pack.name + ".pak", color = MatrixAccent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("${pack.sizeBytes / (1024 * 1024)} MB · Toca para montar zero-copy", color = MatrixMuted, fontSize = 11.sp)
                        }
                        IconButton(onClick = { onDeletePack(pack) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Borrar", tint = MatrixError, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MatrixBorder)
        Spacer(Modifier.height(12.dp))

        Text("Chats guardados por modelo (${state.savedChats.size})", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MatrixText)
        Spacer(Modifier.height(6.dp))
        if (state.savedChats.isEmpty()) {
            Text("Cada modelo guarda y restaura su propio historial automáticamente.", color = MatrixMuted, fontSize = 12.sp)
        } else {
            state.savedChats.forEach { c ->
                Surface(
                    color = MatrixCard,
                    border = BorderStroke(1.dp, MatrixBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(c.modelName, color = MatrixText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("${c.messageCount} msgs", color = MatrixAccent, fontSize = 11.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = MatrixText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = MatrixMuted, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MatrixBg,
                checkedTrackColor = MatrixAccent,
                uncheckedThumbColor = MatrixMuted,
                uncheckedTrackColor = MatrixCard,
            )
        )
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = MatrixText, fontSize = 12.sp)
            Text(valueText, color = MatrixAccent, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = MatrixAccent,
                activeTrackColor = MatrixAccentStrong,
                inactiveTrackColor = MatrixBorder,
            )
        )
    }
}
