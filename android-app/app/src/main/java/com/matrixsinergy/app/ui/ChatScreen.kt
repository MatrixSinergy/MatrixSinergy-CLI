package com.matrixsinergy.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.engine.AgentMode
import com.matrixsinergy.app.engine.AttachmentItem
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.GpuProfile
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.engine.ToolApprovalPolicy
import com.matrixsinergy.app.storage.AppThemeMode
import com.matrixsinergy.app.storage.LocalAssetPack
import com.matrixsinergy.app.ui.theme.LocalMatrixPalette
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    onPickModel: () -> Unit,
    onPickGgufToPack: () -> Unit,
    onPickAttachment: () -> Unit,
    onVoiceInput: ((String) -> Unit) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
) {
    val ui by vm.uiState.collectAsState()
    val pal = LocalMatrixPalette.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    var input by remember { mutableStateOf("") }
    var showEngineSettings by remember { mutableStateOf(false) }
    var showMultiAgentStudio by remember { mutableStateOf(false) }
    var showAppSettings by remember { mutableStateOf(false) }
    var showAssetsSheet by remember { mutableStateOf(false) }
    var monitorExpanded by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val isAtBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = info.totalItemsCount
            total == 0 || lastVisible >= total - 2
        }
    }

    val lastMsg = ui.messages.lastOrNull()
    val streamingLen = (lastMsg?.content?.length ?: 0) + (lastMsg?.thinking?.length ?: 0)

    LaunchedEffect(ui.messages.size) {
        if (ui.messages.isNotEmpty() && isAtBottom && !listState.isScrollInProgress) {
            listState.scrollToItem(ui.messages.lastIndex)
        }
    }
    LaunchedEffect(streamingLen) {
        if (ui.isGenerating && ui.messages.isNotEmpty() && isAtBottom && !listState.isScrollInProgress) {
            listState.scrollToItem(ui.messages.lastIndex)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppNavigationDrawer(
                ui = ui,
                onNewChat = {
                    vm.newChat()
                    scope.launch { drawerState.close() }
                },
                onPickModel = {
                    scope.launch { drawerState.close() }
                    onPickModel()
                },
                onOpenAssets = {
                    scope.launch { drawerState.close() }
                    showAssetsSheet = true
                },
                onOpenEngineSettings = {
                    scope.launch { drawerState.close() }
                    showEngineSettings = true
                },
                onOpenAppSettings = {
                    scope.launch { drawerState.close() }
                    showAppSettings = true
                },
                onOpenMultiAgentStudio = {
                    scope.launch { drawerState.close() }
                    showMultiAgentStudio = true
                },
                onIdleSleep = {
                    vm.idleSleep()
                    scope.launch { drawerState.close() }
                },
                onColdSleep = {
                    vm.coldSleep()
                    scope.launch { drawerState.close() }
                },
            )
        }
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(pal.bg),
            containerColor = pal.bg,
            topBar = {
                Column {
                    TopHeaderBar(
                        ui = ui,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenAssets = { showAssetsSheet = true },
                        onOpenEngineSettings = { showEngineSettings = true },
                    )
                    TelemetryStrip(
                        ui = ui,
                        expanded = monitorExpanded,
                        onToggleExpand = { monitorExpanded = !monitorExpanded },
                        onOpenMultiAgent = { showMultiAgentStudio = true },
                    )
                }
            },
            bottomBar = {
                InputDock(
                    value = input,
                    onValueChange = { input = it },
                    attachments = ui.pendingAttachments,
                    onRemoveAttachment = { vm.removeAttachment(it) },
                    onPickAttachment = onPickAttachment,
                    onVoiceClick = {
                        onVoiceInput { spoken ->
                            input = if (input.isBlank()) spoken else "$input $spoken"
                        }
                    },
                    isSpeaking = ui.isSpeaking,
                    onStopSpeaking = { vm.stopSpeaking() },
                    isGenerating = ui.isGenerating,
                    busyLoading = ui.isLoadingModel || ui.isPackingAsset,
                    onSend = {
                        val txt = input.trim()
                        if (txt.isNotEmpty() || ui.pendingAttachments.isNotEmpty()) {
                            vm.sendPrompt(txt)
                            input = ""
                        }
                    },
                    onStop = { vm.stopGeneration() },
                )
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (ui.isLoadingModel || ui.isPackingAsset) {
                        ProgressCard(
                            title = if (ui.isPackingAsset) "Empaquetando Asset .pak (4KB)" else "Montando Asset Zero-Copy",
                            stage = if (ui.isPackingAsset) ui.packStage else ui.loadStage,
                            progress = if (ui.isPackingAsset) ui.packProgress else ui.loadProgress,
                            canCancel = ui.isLoadingModel,
                            onCancel = { vm.cancelLoadOrGeneration() },
                        )
                    }

                    if (ui.messages.isEmpty()) {
                        EmptyGalleryState(
                            ui = ui,
                            onPickModel = onPickModel,
                            onOpenAssets = { showAssetsSheet = true },
                            onQuickPrompt = { prompt -> input = prompt },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(ui.messages, key = { it.id }) { msg ->
                                if (msg.shellCommand != null || msg.shellState != null) {
                                    LiveToolCard(
                                        msg = msg,
                                        onApprove = { allow -> vm.approveTool(msg.id, allow) },
                                        onStop = { vm.stopShell(msg.id) },
                                        onRerun = { cmd -> vm.rerunShell(msg.id, cmd) },
                                        onSendStdin = { txt -> vm.sendShellInput(msg.id, txt) },
                                    )
                                } else {
                                    EdgeGalleryMessageItem(
                                        msg = msg,
                                        canRetry = !ui.isGenerating && !ui.isLoadingModel,
                                        onSpeak = { vm.speakText(msg.content) },
                                        onRetry = { prompt -> vm.retryPrompt(prompt) },
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = !isAtBottom && ui.messages.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 12.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            scope.launch {
                                if (ui.messages.isNotEmpty()) {
                                    listState.animateScrollToItem(ui.messages.lastIndex)
                                }
                            }
                        },
                        shape = CircleShape,
                        containerColor = pal.card,
                        contentColor = pal.accent,
                    ) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Ir al final")
                    }
                }
            }
        }
    }

    if (showEngineSettings) {
        ModalBottomSheet(
            onDismissRequest = { showEngineSettings = false },
            containerColor = pal.surface,
        ) {
            EngineSettingsSheet(
                ui = ui,
                onSelectPreset = { vm.selectPreset(it) },
                onSelectGpuProfile = { vm.setGpuProfile(it) },
                onToggleRepackTurbo = { vm.setRepackTurbo(it) },
                onUpdateSettings = { vm.updateSettings(it) },
                onReloadModel = {
                    showEngineSettings = false
                    vm.reloadActiveModel()
                },
                onClose = { showEngineSettings = false },
            )
        }
    }

    if (showMultiAgentStudio) {
        ModalBottomSheet(
            onDismissRequest = { showMultiAgentStudio = false },
            containerColor = pal.surface,
        ) {
            MultiAgentStudioSheet(
                ui = ui,
                onToggleMultiAgent = { enabled ->
                    vm.setAgentMode(if (enabled) AgentMode.MULTI_AGENT else AgentMode.SINGLE)
                },
                onUpdateRole = { id, fn -> vm.updateAgentRole(id, fn) },
                onResetRoles = { vm.resetAgentRoles() },
                onClose = { showMultiAgentStudio = false },
            )
        }
    }

    if (showAppSettings) {
        ModalBottomSheet(
            onDismissRequest = { showAppSettings = false },
            containerColor = pal.surface,
        ) {
            AppSettingsSheet(
                ui = ui,
                onSelectTheme = { vm.setThemeMode(it) },
                onToggleWeb = { vm.setWebEnabled(it) },
                onToggleShell = { vm.setShellEnabled(it) },
                onSelectApprovalPolicy = { vm.setToolApprovalPolicy(it) },
                onToggleAutoTts = { vm.setAutoTtsEnabled(it) },
                onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
                onClose = { showAppSettings = false },
            )
        }
    }

    if (showAssetsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAssetsSheet = false },
            containerColor = pal.surface,
        ) {
            AssetsSheet(
                ui = ui,
                onPickModel = {
                    showAssetsSheet = false
                    onPickModel()
                },
                onPickGgufToPack = {
                    showAssetsSheet = false
                    onPickGgufToPack()
                },
                onLoadPack = { pack ->
                    showAssetsSheet = false
                    vm.loadModelFromFile(pack.file)
                },
                onDeletePack = { vm.deleteAssetPack(it) },
                onClose = { showAssetsSheet = false },
            )
        }
    }
}

@Composable
private fun TelemetryStrip(
    ui: ChatUiState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpenMultiAgent: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val tel = ui.telemetry
    val modelMb = (ui.activeModel?.sizeBytes ?: 0L) / (1024L * 1024L)
    val accel = when {
        ui.activeModel == null -> "Sin modelo"
        ui.activeModel.gpuLayers > 0 -> "GPU ${ui.activeModel.gpuLayers}L"
        else -> "CPU ${tel.cpuCores}c"
    }
    val isMulti = ui.settings.agentMode == AgentMode.MULTI_AGENT

    Surface(
        color = pal.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Outlined.Speed,
                        contentDescription = null,
                        tint = pal.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "RAM ${tel.appAnonMb}MB anon · ${tel.sysAvailMb}/${tel.sysTotalMb}MB libre · $accel",
                        color = pal.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isMulti) pal.accent.copy(alpha = 0.2f) else pal.card,
                    border = BorderStroke(1.dp, if (isMulti) pal.accent else pal.border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenMultiAgent() },
                ) {
                    val activeCount = ui.multiAgentRoles.count { it.enabled }
                    Text(
                        text = if (isMulti) "Multi ${activeCount}x" else "Individual",
                        color = if (isMulti) pal.accent else pal.muted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(pal.card)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "MONITOR HARDWARE Y ASSET ZERO-COPY",
                        color = pal.accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Proceso: RSS ${tel.appRssMb} MB (Anon ${tel.appAnonMb} MB · PageCache ${tel.appFileMb} MB · Swap ${tel.appSwapMb} MB)",
                        color = pal.text,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (modelMb > 0) {
                        val savedMb = (modelMb - tel.appAnonMb).coerceAtLeast(0L)
                        Text(
                            text = "Modelo en disco: $modelMb MB · Ahorro RAM Anon Zero-Copy: ~$savedMb MB",
                            color = pal.accent,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        text = "${tel.androidVersion} · ${ui.topology}",
                        color = pal.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (ui.activeModel != null && !ui.activeModel.isDirectAsset) {
                        Text(
                            text = "Tip: este modelo está montado vía SAF/FUSE. Usa 'Modelos → Crear .pak 4KB' para almacenamiento directo sin FUSE (más fluido en 3–4 GB RAM).",
                            color = pal.amber,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            HorizontalDivider(color = pal.border.copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun TopHeaderBar(
    ui: ChatUiState,
    onOpenDrawer: () -> Unit,
    onOpenAssets: () -> Unit,
    onOpenEngineSettings: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val dotColor = when (ui.engineState) {
        EngineState.GENERATING -> pal.amber
        EngineState.READY_ACTIVE -> pal.accent
        EngineState.IDLE_SLEEPING -> pal.muted
        EngineState.COLD_UNLOADED -> pal.border
    }

    Surface(
        color = pal.bg,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onOpenDrawer) {
                Icon(Icons.Outlined.Menu, contentDescription = "Menú", tint = pal.text)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpenAssets() }
                    .padding(horizontal = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = ui.activeModel?.displayName ?: "MatrixSinergy",
                        color = pal.text,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = ui.statusBanner,
                    color = pal.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = pal.card,
                border = BorderStroke(1.dp, pal.border),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onOpenAssets() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Inventory2,
                        contentDescription = null,
                        tint = pal.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("Modelos", color = pal.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            IconButton(onClick = onOpenEngineSettings) {
                Icon(Icons.Outlined.Tune, contentDescription = "Ajustes del motor", tint = pal.text)
            }
        }
    }
}

@Composable
private fun AppNavigationDrawer(
    ui: ChatUiState,
    onNewChat: () -> Unit,
    onPickModel: () -> Unit,
    onOpenAssets: () -> Unit,
    onOpenEngineSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenMultiAgentStudio: () -> Unit,
    onIdleSleep: () -> Unit,
    onColdSleep: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val itemColors = NavigationDrawerItemDefaults.colors(
        unselectedContainerColor = Color.Transparent,
        unselectedTextColor = pal.text,
        unselectedIconColor = pal.accent,
    )

    ModalDrawerSheet(
        drawerContainerColor = pal.surface,
        drawerContentColor = pal.text,
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "MatrixSinergy",
                color = pal.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            Text(
                text = "v0.8.0 · Asset Zero-Copy · GFM · Multi-Agente",
                color = pal.accent,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Text(
                text = "RAM App: ${ui.telemetry.appAnonMb} MB anon · Libre: ${ui.telemetry.sysAvailMb}/${ui.telemetry.sysTotalMb} MB",
                color = pal.muted,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = pal.border)
            Spacer(Modifier.height(6.dp))

            NavigationDrawerItem(
                label = { Text("Nuevo chat") },
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                selected = false,
                onClick = onNewChat,
                colors = itemColors,
            )
            NavigationDrawerItem(
                label = {
                    val active = ui.settings.agentMode == AgentMode.MULTI_AGENT
                    Text(if (active) "Estudio Multi-Agente (Activo)" else "Estudio Multi-Agente")
                },
                icon = { Icon(Icons.Outlined.Groups, contentDescription = null) },
                selected = false,
                onClick = onOpenMultiAgentStudio,
                colors = itemColors,
            )
            NavigationDrawerItem(
                label = { Text("Abrir modelo (.pak / .gguf)") },
                icon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                selected = false,
                onClick = onPickModel,
                colors = itemColors,
            )
            NavigationDrawerItem(
                label = { Text("Biblioteca Asset Packs (${ui.assetPacks.size})") },
                icon = { Icon(Icons.Outlined.Inventory2, contentDescription = null) },
                selected = false,
                onClick = onOpenAssets,
                colors = itemColors,
            )
            NavigationDrawerItem(
                label = { Text("Ajustes del Motor Asset") },
                icon = { Icon(Icons.Outlined.Memory, contentDescription = null) },
                selected = false,
                onClick = onOpenEngineSettings,
                colors = itemColors,
            )
            NavigationDrawerItem(
                label = { Text("Ajustes de la App y Temas") },
                icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                selected = false,
                onClick = onOpenAppSettings,
                colors = itemColors,
            )

            if (ui.activeModel != null) {
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = pal.border)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "ENERGÍA DEL MODELO",
                    color = pal.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onIdleSleep,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, pal.border),
                        contentPadding = PaddingValues(vertical = 6.dp),
                    ) {
                        Text("Reposo N1", color = pal.text, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onColdSleep,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, pal.error.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(vertical = 6.dp),
                    ) {
                        Text("Descargar", color = pal.error, fontSize = 12.sp)
                    }
                }
            }

            if (ui.savedChats.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = pal.border)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "CHATS GUARDADOS POR MODELO",
                    color = pal.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                ui.savedChats.take(12).forEach { chat ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = chat.modelName,
                            color = pal.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${chat.messageCount} mensajes guardados",
                            color = pal.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeGalleryMessageItem(
    msg: ChatMessage,
    canRetry: Boolean,
    onSpeak: () -> Unit,
    onRetry: (String) -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val clipboard = LocalClipboardManager.current

    if (msg.isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canRetry && !msg.retryPrompt.isNullOrBlank()) {
                IconButton(
                    onClick = { onRetry(msg.retryPrompt) },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = "Reintentar prompt",
                        tint = pal.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                color = pal.userBubble,
                border = BorderStroke(1.dp, pal.border),
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                Text(
                    text = msg.content,
                    color = pal.text,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    } else {
        var thinkExpanded by remember(msg.id) { mutableStateOf(false) }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = pal.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = msg.agentRole,
                        color = pal.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (msg.isStreaming && msg.liveProgress.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = pal.amber.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, pal.amber.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = msg.liveProgress,
                                color = pal.amber,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                if (!msg.isStreaming && msg.content.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onSpeak,
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.VolumeUp,
                                contentDescription = "Leer en voz alta",
                                tint = pal.muted,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(msg.content)) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                Icons.Outlined.ContentCopy,
                                contentDescription = "Copiar respuesta",
                                tint = pal.muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (msg.thinking.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = pal.card,
                    border = BorderStroke(1.dp, pal.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { thinkExpanded = !thinkExpanded },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Outlined.Psychology,
                                    contentDescription = null,
                                    tint = pal.amber,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (msg.isStreaming && msg.content.isEmpty()) "Razonando en vivo..." else "Proceso de razonamiento",
                                    color = pal.amber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Icon(
                                if (thinkExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = pal.muted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (thinkExpanded || (msg.isStreaming && msg.content.isEmpty())) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = msg.thinking,
                                color = pal.muted,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }

            if (msg.content.isNotEmpty()) {
                MarkdownText(markdown = msg.content, isStreaming = msg.isStreaming)
            } else if (msg.isStreaming && msg.thinking.isEmpty()) {
                Text(
                    text = msg.liveProgress.ifEmpty { "Preparando tokens..." },
                    color = pal.muted,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }

            if (msg.failed && canRetry && !msg.retryPrompt.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onRetry(msg.retryPrompt) },
                    border = BorderStroke(1.dp, pal.accent),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = pal.accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Reintentar prompt", color = pal.accent, fontSize = 12.sp)
                }
            }

            if (msg.stats.isNotEmpty()) {
                Text(
                    text = msg.stats,
                    color = pal.muted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun EmptyGalleryState(
    ui: ChatUiState,
    onPickModel: () -> Unit,
    onOpenAssets: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pal = LocalMatrixPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.AutoAwesome,
            contentDescription = null,
            tint = pal.accent,
            modifier = Modifier.size(38.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (ui.activeModel != null) ui.activeModel.displayName else "MatrixSinergy Asset Engine",
            color = pal.text,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (ui.activeModel != null) {
                "Activo en Zero-Copy (${if (ui.activeModel.gpuLayers > 0) "GPU ${ui.activeModel.gpuLayers}L" else "CPU ARM64"} · ctx ${ui.activeModel.nCtx}). El modelo puede ejecutar Shell y Web de forma autónoma y sigue generando en segundo plano si sales de la app."
            } else {
                "Monta cualquier modelo .pak (4KB) o .gguf con Zero-Copy. Toca la barra superior de RAM para ver el monitor en vivo."
            },
            color = pal.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )

        if (ui.gpuCrashReverted) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = pal.amber.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, pal.amber.copy(alpha = 0.5f)),
            ) {
                Text(
                    text = "Protección GPU: el driver Vulkan falló en el último intento y se revirtió automáticamente a CPU optimizado.",
                    color = pal.amber,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        if (ui.activeModel == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onPickModel,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = pal.accentStrong),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Abrir modelo", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onOpenAssets,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, pal.border),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Asset Packs", color = pal.text)
                }
            }
        } else {
            val suggestions = listOf(
                "Revisa el sistema de este Android usando la terminal y dime arquitectura y memoria libre",
                "Busca en internet las últimas novedades sobre modelos GGUF y resúmelas",
                "Diseña un script Python rápido y verifícalo paso a paso",
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestions.forEach { s ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = pal.card,
                        border = BorderStroke(1.dp, pal.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onQuickPrompt(s) },
                    ) {
                        Text(
                            text = s,
                            color = pal.text,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InputDock(
    value: String,
    onValueChange: (String) -> Unit,
    attachments: List<AttachmentItem>,
    onRemoveAttachment: (String) -> Unit,
    onPickAttachment: () -> Unit,
    onVoiceClick: () -> Unit,
    isSpeaking: Boolean,
    onStopSpeaking: () -> Unit,
    isGenerating: Boolean,
    busyLoading: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val pal = LocalMatrixPalette.current

    Surface(
        color = pal.surface,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(BorderStroke(0.5.dp, pal.border))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isSpeaking) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = pal.accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, pal.accent),
                        modifier = Modifier.clickable { onStopSpeaking() },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Stop, contentDescription = null, tint = pal.accent, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Detener voz", color = pal.accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            if (attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    attachments.forEach { a ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = pal.card,
                            border = BorderStroke(1.dp, pal.border),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = a.displayName,
                                    color = pal.text,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 150.dp),
                                )
                                IconButton(
                                    onClick = { onRemoveAttachment(a.id) },
                                    modifier = Modifier.size(22.dp),
                                ) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Quitar", tint = pal.muted, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(
                    onClick = onPickAttachment,
                    enabled = !busyLoading && !isGenerating,
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(Icons.Outlined.AttachFile, contentDescription = "Adjuntar archivo o media", tint = pal.muted)
                }

                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            "Pide algo al modelo...",
                            color = pal.muted,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = pal.text,
                        unfocusedTextColor = pal.text,
                        focusedBorderColor = pal.accent,
                        unfocusedBorderColor = pal.border,
                        focusedContainerColor = pal.bg,
                        unfocusedContainerColor = pal.bg,
                        cursorColor = pal.accent,
                    ),
                )

                IconButton(
                    onClick = onVoiceClick,
                    enabled = !busyLoading && !isGenerating,
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(Icons.Outlined.Mic, contentDescription = "Dictar por voz", tint = pal.muted)
                }

                if (isGenerating) {
                    Surface(
                        shape = CircleShape,
                        color = pal.error,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .clickable { onStop() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Stop, contentDescription = "Detener", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                } else {
                    val canSend = !busyLoading && (value.isNotBlank() || attachments.isNotEmpty())
                    Surface(
                        shape = CircleShape,
                        color = if (canSend) pal.accentStrong else pal.card,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .clickable(enabled = canSend) { onSend() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Send,
                                contentDescription = "Enviar",
                                tint = if (canSend) Color.White else pal.muted,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressCard(
    title: String,
    stage: String,
    progress: Float,
    canCancel: Boolean,
    onCancel: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val pct = (progress.coerceIn(0f, 1f) * 100f).roundToInt()

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = pal.card,
        border = BorderStroke(1.dp, pal.border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = pal.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$pct%",
                    color = pal.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = pal.accent,
                trackColor = pal.border,
            )
            Text(
                text = stage.ifEmpty { "Procesando..." },
                color = pal.muted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (canCancel) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, pal.error),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Cancelar carga", color = pal.error, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun EngineSettingsSheet(
    ui: ChatUiState,
    onSelectPreset: (PerfPreset) -> Unit,
    onSelectGpuProfile: (GpuProfile) -> Unit,
    onToggleRepackTurbo: (Boolean) -> Unit,
    onUpdateSettings: ((EngineSettings) -> EngineSettings) -> Unit,
    onReloadModel: () -> Unit,
    onClose: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val s = ui.settings
    var sysPrompt by remember(s.systemPrompt) { mutableStateOf(s.systemPrompt) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Ajustes del Motor (Chat Individual)", color = pal.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            text = "Zero-Copy Asset (--no-repack, KV q4_0, Flash-Attn, POSIX_FADV_RANDOM). Para roles encadenados usa 'Estudio Multi-Agente' en el menú.",
            color = pal.muted,
            fontSize = 12.sp,
        )

        // Ventana de contexto 2K..32K
        Text("Ventana de contexto (limitada al máximo del modelo)", color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PerfPreset.entries.forEach { preset ->
                val selected = s.nCtx == preset.nCtx
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) pal.accent.copy(alpha = 0.2f) else pal.card,
                    border = BorderStroke(1.dp, if (selected) pal.accent else pal.border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectPreset(preset) },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(preset.title, color = if (selected) pal.accent else pal.text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(preset.subtitle, color = pal.muted, fontSize = 10.sp)
                    }
                }
            }
        }

        // Perfil GPU Vulkan Híbrido (con prueba aislada anti-crash en subproceso)
        Text("Aceleración CPU / GPU Vulkan (Prueba segura anti-crash)", color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(
            text = "Estado GPU: ${ui.gpuProbeStatus}",
            color = pal.muted,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GpuProfile.entries.forEach { prof ->
                val selected = s.gpuProfile == prof
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) pal.accent.copy(alpha = 0.2f) else pal.card,
                    border = BorderStroke(1.dp, if (selected) pal.accent else pal.border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectGpuProfile(prof) },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(prof.title, color = if (selected) pal.accent else pal.text, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        Text(prof.subtitle, color = pal.muted, fontSize = 10.sp)
                    }
                }
            }
        }

        // Modo Asset: Zero-Copy Puro vs Turbo NEON (Repack ARM64)
        ToggleRow(
            title = "Turbo NEON (Repack ARM64 +30-45% tok/s)",
            subtitle = if (s.repackWeights) {
                "Activo: reempaqueta tensores para máxima velocidad CPU si sobra RAM"
            } else {
                "Desactivado (Zero-Copy Puro): mínima RAM anónima, ideal para 4 GB o modelos grandes"
            },
            checked = s.repackWeights,
            onCheckedChange = onToggleRepackTurbo,
        )

        if (ui.activeModel != null) {
            val needsReload = ui.activeModel.nCtx != s.nCtx ||
                ui.activeModel.gpuLayers != s.gpuProfile.layers ||
                ui.activeModel.repackWeights != s.repackWeights
            if (needsReload) {
                Button(
                    onClick = onReloadModel,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = pal.accentStrong),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Aplicar cambios y recargar modelo", color = Color.White)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Modo Razonamiento (Thinking)", color = pal.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("Muestra el proceso de pensamiento en modelos compatibles", color = pal.muted, fontSize = 11.5.sp)
            }
            Switch(
                checked = s.enableThinking,
                onCheckedChange = { v -> onUpdateSettings { it.copy(enableThinking = v) } },
                colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
            )
        }

        SettingSlider(
            label = "Temperatura",
            valueText = "%.2f".format(s.temperature),
            value = s.temperature,
            range = 0f..1.5f,
            onChange = { v -> onUpdateSettings { it.copy(temperature = v) } },
        )
        SettingSlider(
            label = "Top-P",
            valueText = "%.2f".format(s.topP),
            value = s.topP,
            range = 0.1f..1.0f,
            onChange = { v -> onUpdateSettings { it.copy(topP = v) } },
        )
        SettingSlider(
            label = "Top-K",
            valueText = "${s.topK}",
            value = s.topK.toFloat(),
            range = 1f..100f,
            onChange = { v -> onUpdateSettings { it.copy(topK = v.roundToInt()) } },
        )
        SettingSlider(
            label = "Penalización repetición",
            valueText = "%.2f".format(s.repeatPenalty),
            value = s.repeatPenalty,
            range = 1.0f..1.5f,
            onChange = { v -> onUpdateSettings { it.copy(repeatPenalty = v) } },
        )
        SettingSlider(
            label = "Máximo de tokens de respuesta",
            valueText = "${s.maxTokens}",
            value = s.maxTokens.toFloat(),
            range = 128f..4096f,
            onChange = { v -> onUpdateSettings { it.copy(maxTokens = (v / 64f).roundToInt() * 64) } },
        )

        OutlinedTextField(
            value = sysPrompt,
            onValueChange = {
                sysPrompt = it
                onUpdateSettings { st -> st.copy(systemPrompt = it) }
            },
            label = { Text("System Prompt", color = pal.muted) },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = pal.text,
                unfocusedTextColor = pal.text,
                focusedBorderColor = pal.accent,
                unfocusedBorderColor = pal.border,
            ),
        )

        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Text("Cerrar", color = pal.accent)
        }
    }
}

@Composable
private fun AppSettingsSheet(
    ui: ChatUiState,
    onSelectTheme: (AppThemeMode) -> Unit,
    onToggleWeb: (Boolean) -> Unit,
    onToggleShell: (Boolean) -> Unit,
    onSelectApprovalPolicy: (ToolApprovalPolicy) -> Unit,
    onToggleAutoTts: (Boolean) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onClose: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Ajustes de la App y Herramientas", color = pal.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Palette, contentDescription = null, tint = pal.accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Tema visual", color = pal.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppThemeMode.entries.forEach { mode ->
                val selected = ui.themeMode == mode
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) pal.accent.copy(alpha = 0.2f) else pal.card,
                    border = BorderStroke(1.dp, if (selected) pal.accent else pal.border),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectTheme(mode) },
                ) {
                    Text(
                        text = mode.label,
                        color = if (selected) pal.accent else pal.text,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = pal.border)

        ToggleRow(
            title = "Shell Autónomo del Modelo",
            subtitle = "El modelo puede ejecutar comandos en /system/bin/sh y analizar su salida (igual que Termux)",
            checked = ui.shellEnabled,
            onCheckedChange = onToggleShell,
        )
        ToggleRow(
            title = "Acceso Web Autónomo (y comando `web` en Shell)",
            subtitle = "El modelo puede buscar en internet o usar `web \"url\"` desde el shell",
            checked = ui.webEnabled,
            onCheckedChange = onToggleWeb,
        )

        // Política de confirmación para Shell y Web
        Text("Confirmación al ejecutar Shell o Web", color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ToolApprovalPolicy.entries.forEach { policy ->
                val selected = ui.toolApprovalPolicy == policy
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) pal.accent.copy(alpha = 0.2f) else pal.card,
                    border = BorderStroke(1.dp, if (selected) pal.accent else pal.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectApprovalPolicy(policy) },
                ) {
                    Text(
                        text = policy.label,
                        color = if (selected) pal.accent else pal.text,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        ToggleRow(
            title = "Lectura automática por voz (TTS)",
            subtitle = "Lee en voz alta la respuesta final al terminar",
            checked = ui.autoTtsEnabled,
            onCheckedChange = onToggleAutoTts,
        )

        HorizontalDivider(color = pal.border)

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = pal.card,
            border = BorderStroke(1.dp, pal.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Procesamiento en segundo plano", color = pal.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (ui.batteryUnrestricted) {
                        "Batería sin restricciones activa: el modelo sigue generando en segundo plano incluso al cambiar de app."
                    } else {
                        "Recomendado: desactiva el ahorro de batería para que Android no pause el CPU cuando salgas de la app."
                    },
                    color = pal.muted,
                    fontSize = 12.sp,
                )
                if (!ui.batteryUnrestricted) {
                    OutlinedButton(
                        onClick = onRequestBatteryUnrestricted,
                        border = BorderStroke(1.dp, pal.accent),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Permitir ejecución sin restricciones", color = pal.accent, fontSize = 12.sp)
                    }
                }
            }
        }

        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Text("Cerrar", color = pal.accent)
        }
    }
}

@Composable
private fun AssetsSheet(
    ui: ChatUiState,
    onPickModel: () -> Unit,
    onPickGgufToPack: () -> Unit,
    onLoadPack: (LocalAssetPack) -> Unit,
    onDeletePack: (LocalAssetPack) -> Unit,
    onClose: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Modelos y Asset Packs (.pak 4KB)", color = pal.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            text = "Carpeta directa (sin FUSE): ${ui.assetPackDirPath}",
            color = pal.muted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onPickModel,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = pal.accentStrong),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Abrir .pak/.gguf", color = Color.White, fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onPickGgufToPack,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, pal.accent),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Crear .pak 4KB", color = pal.accent, fontSize = 12.sp)
            }
        }

        if (ui.assetPacks.isEmpty()) {
            Text(
                text = "Aún no hay Asset Packs creados en esta carpeta. En Android 11+ o equipos de 3–4 GB RAM, 'Crear .pak 4KB' evita la capa FUSE y acelera el mmap Zero-Copy.",
                color = pal.muted,
                fontSize = 12.5.sp,
            )
        } else {
            ui.assetPacks.forEach { pack ->
                val mb = pack.sizeBytes / (1024 * 1024)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = pal.card,
                    border = BorderStroke(1.dp, pal.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onLoadPack(pack) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pack.file.name,
                                color = pal.text,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$mb MB · Asset Pack 4KB Directo",
                                color = pal.muted,
                                fontSize = 11.sp,
                            )
                        }
                        IconButton(onClick = { onDeletePack(pack) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Eliminar", tint = pal.error)
                        }
                    }
                }
            }
        }

        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Text("Cerrar", color = pal.accent)
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val pal = LocalMatrixPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = pal.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = pal.muted, fontSize = 11.5.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
        )
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val pal = LocalMatrixPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = pal.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(valueText, color = pal.accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = pal.accent,
                activeTrackColor = pal.accentStrong,
                inactiveTrackColor = pal.border,
            ),
        )
    }
}
