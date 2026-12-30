package com.matrixsinergy.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.ui.theme.MatrixBg
import com.matrixsinergy.app.ui.theme.MatrixBorder
import com.matrixsinergy.app.ui.theme.MatrixCard
import com.matrixsinergy.app.ui.theme.MatrixError
import com.matrixsinergy.app.ui.theme.MatrixGreen
import com.matrixsinergy.app.ui.theme.MatrixGreenDim
import com.matrixsinergy.app.ui.theme.MatrixSurface
import com.matrixsinergy.app.ui.theme.MatrixText

@Composable
fun ChatScreen(
    vm: ChatViewModel,
    onPickModel: () -> Unit,
) {
    val state by vm.uiState.collectAsState()
    var input by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MatrixBg,
        topBar = {
            Surface(color = MatrixSurface, tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "MatrixSinergy Engine",
                                color = MatrixGreen,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                            Text(
                                text = "${state.engineState.label} · ${state.statusBanner}",
                                color = MatrixGreenDim,
                                fontSize = 12.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onPickModel,
                                border = BorderStroke(1.dp, MatrixBorder)
                            ) {
                                Text("Montar", color = MatrixGreen, fontSize = 12.sp)
                            }
                            if (state.activeModel != null) {
                                OutlinedButton(
                                    onClick = { vm.coldSleep() },
                                    border = BorderStroke(1.dp, MatrixBorder)
                                ) {
                                    Text("Sleep", color = MatrixGreenDim, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.topology,
                        color = MatrixGreenDim,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    MessageBubble(msg)
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Escribe tu consulta...", color = MatrixGreenDim) },
                    singleLine = false,
                    maxLines = 4
                )
                Spacer(Modifier.width(8.dp))
                if (state.isGenerating) {
                    Button(
                        onClick = { vm.stopGeneration() },
                        colors = ButtonDefaults.buttonColors(containerColor = MatrixError)
                    ) {
                        Text("Stop", color = MatrixBg, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = {
                            vm.sendPrompt(input)
                            input = ""
                        },
                        enabled = state.activeModel != null && input.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = MatrixGreen)
                    ) {
                        Text("Enviar", color = MatrixBg, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage) {
    var expandThink by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (msg.isUser) MatrixSurface else MatrixCard,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(12.dp)
    ) {
        Text(
            text = if (msg.isUser) "❯ Tú" else "│ Matrix",
            color = if (msg.isUser) MatrixGreen else MatrixGreenDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))

        if (msg.thinking.isNotEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expandThink = !expandThink },
                colors = CardDefaults.cardColors(containerColor = MatrixBg),
                border = BorderStroke(1.dp, MatrixBorder),
                shape = RoundedCornerShape(8.dp)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = if (expandThink) "▾ Thinking (en vivo)" else "▸ Thinking (oculto)",
                        color = MatrixGreenDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (expandThink) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = msg.thinking,
                            color = MatrixGreenDim,
                            fontSize = 12.sp,
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        if (msg.isStreaming && msg.thinking.isEmpty() && msg.content.isEmpty()) {
            Text(
                text = "Procesando prompt...",
                color = MatrixGreenDim,
                fontSize = 12.sp,
                fontStyle = FontStyle.Italic
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MatrixGreen,
                trackColor = MatrixBorder
            )
        }

        if (msg.content.isNotEmpty()) {
            Text(
                text = msg.content,
                color = MatrixText,
                fontSize = 14.sp
            )
        }

        if (msg.stats.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = msg.stats,
                color = MatrixGreenDim,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
