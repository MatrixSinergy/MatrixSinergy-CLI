package com.matrixsinergy.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.engine.AgentMode
import com.matrixsinergy.app.engine.AgentRoleConfig
import com.matrixsinergy.app.ui.theme.LocalMatrixPalette
import kotlin.math.roundToInt

/**
 * Estudio Multi-Agente independiente de los ajustes del Chat Individual.
 * Explica cómo se encadenan los roles sobre el mismo modelo Zero-Copy (0 MB RAM extra)
 * y permite editar nombre, caja de instrucciones, temperatura, tokens y herramientas por agente.
 */
@Composable
fun MultiAgentStudioSheet(
    ui: ChatUiState,
    onToggleMultiAgent: (Boolean) -> Unit,
    onUpdateRole: (Int, (AgentRoleConfig) -> AgentRoleConfig) -> Unit,
    onResetRoles: () -> Unit,
    onClose: () -> Unit,
) {
    val pal = LocalMatrixPalette.current
    val isMulti = ui.settings.agentMode == AgentMode.MULTI_AGENT
    val activeChain = ui.multiAgentRoles.filter { it.enabled }.joinToString(" ➔ ") { it.name }
        .ifEmpty { "Ningún agente activo" }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Groups, contentDescription = null, tint = pal.accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Estudio Multi-Agente", color = pal.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Switch(
                checked = isMulti,
                onCheckedChange = onToggleMultiAgent,
                colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
            )
        }

        // Explicación clara de cómo se unen los agentes
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = pal.card,
            border = BorderStroke(1.dp, pal.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Cómo trabajan unidos (0 MB RAM extra)", color = pal.accent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "Los agentes comparten el mismo modelo Asset Zero-Copy cargado y se pasan su trabajo en cadena automáticamente. Esta configuración es independiente del Chat Individual.",
                    color = pal.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Flujo: Usuario ➔ $activeChain",
                    color = pal.text,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Tarjeta editable para cada Agente
        ui.multiAgentRoles.forEach { role ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = pal.card,
                border = BorderStroke(1.dp, if (role.enabled) pal.accent.copy(alpha = 0.45f) else pal.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Agente #${role.id}",
                            color = pal.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Switch(
                            checked = role.enabled,
                            onCheckedChange = { v -> onUpdateRole(role.id) { it.copy(enabled = v) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
                        )
                    }

                    OutlinedTextField(
                        value = role.name,
                        onValueChange = { v -> onUpdateRole(role.id) { it.copy(name = v) } },
                        label = { Text("Nombre del rol", color = pal.muted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = pal.text,
                            unfocusedTextColor = pal.text,
                            focusedBorderColor = pal.accent,
                            unfocusedBorderColor = pal.border,
                        ),
                    )

                    OutlinedTextField(
                        value = role.instructions,
                        onValueChange = { v -> onUpdateRole(role.id) { it.copy(instructions = v) } },
                        label = { Text("Caja de instrucciones del rol", color = pal.muted) },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = pal.text,
                            unfocusedTextColor = pal.text,
                            focusedBorderColor = pal.accent,
                            unfocusedBorderColor = pal.border,
                        ),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Temperatura: %.2f".format(role.temperature), color = pal.muted, fontSize = 11.5.sp)
                        Text("Máx. tokens: ${role.maxTokens}", color = pal.muted, fontSize = 11.5.sp)
                    }
                    Slider(
                        value = role.temperature.coerceIn(0f, 1.2f),
                        onValueChange = { v -> onUpdateRole(role.id) { it.copy(temperature = v) } },
                        valueRange = 0f..1.2f,
                        colors = SliderDefaults.colors(thumbColor = pal.accent, activeTrackColor = pal.accentStrong),
                    )
                    Slider(
                        value = role.maxTokens.toFloat().coerceIn(128f, 2048f),
                        onValueChange = { v ->
                            val snapped = (v / 64f).roundToInt() * 64
                            onUpdateRole(role.id) { it.copy(maxTokens = snapped) }
                        },
                        valueRange = 128f..2048f,
                        colors = SliderDefaults.colors(thumbColor = pal.accent, activeTrackColor = pal.accentStrong),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Shell", color = pal.text, fontSize = 12.sp)
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = role.allowShell,
                                onCheckedChange = { v -> onUpdateRole(role.id) { it.copy(allowShell = v) } },
                                colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Web", color = pal.text, fontSize = 12.sp)
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = role.allowWeb,
                                onCheckedChange = { v -> onUpdateRole(role.id) { it.copy(allowWeb = v) } },
                                colors = SwitchDefaults.colors(checkedTrackColor = pal.accentStrong),
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = pal.border)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onResetRoles,
                border = BorderStroke(1.dp, pal.border),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Outlined.RestartAlt, contentDescription = null, tint = pal.muted, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Restaurar roles", color = pal.text, fontSize = 12.sp)
            }
            TextButton(onClick = onClose) {
                Text("Cerrar", color = pal.accent)
            }
        }
    }
}
