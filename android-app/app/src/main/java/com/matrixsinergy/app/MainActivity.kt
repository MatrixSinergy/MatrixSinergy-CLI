package com.matrixsinergy.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AppThemeMode
import com.matrixsinergy.app.tools.VoiceManager
import com.matrixsinergy.app.ui.ChatScreen
import com.matrixsinergy.app.ui.ChatViewModel
import com.matrixsinergy.app.ui.theme.MatrixTheme

class MainActivity : ComponentActivity() {

    private val vm: ChatViewModel by viewModels()
    private var bound = false
    private var pendingVoiceCallback: ((String) -> Unit)? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? ModelOrchestratorService.LocalBinder ?: return
            vm.attachService(binder.getService())
            bound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val audioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchSpeechInput()
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull().orEmpty().trim()
            if (text.isNotEmpty()) {
                pendingVoiceCallback?.invoke(text)
            }
        }
        pendingVoiceCallback = null
    }

    private val pickModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            vm.loadModel(this, uri, queryDisplayName(uri))
        }
    }

    private val pickGgufToPackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            vm.packAndMountGguf(this, uri, queryDisplayName(uri))
        }
    }

    private val pickAttachmentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            vm.addAttachment(this, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBars(AppThemeMode.MATRIX)

        // Inicializa EngineHolder inmediatamente sin esperar al ForegroundService
        vm.initialize(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        try {
            val svcIntent = Intent(this, ModelOrchestratorService::class.java)
            ContextCompat.startForegroundService(this, svcIntent)
            bindService(svcIntent, connection, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
        }

        setContent {
            val ui by vm.uiState.collectAsState()
            LaunchedEffect(ui.themeMode) {
                applySystemBars(ui.themeMode)
            }
            MatrixTheme(mode = ui.themeMode) {
                ChatScreen(
                    vm = vm,
                    onPickModel = { pickModelLauncher.launch(arrayOf("*/*")) },
                    onPickGgufToPack = { pickGgufToPackLauncher.launch(arrayOf("*/*")) },
                    onPickAttachment = { pickAttachmentLauncher.launch(arrayOf("*/*")) },
                    onVoiceInput = { onResult ->
                        pendingVoiceCallback = onResult
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED
                        ) {
                            launchSpeechInput()
                        } else {
                            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onRequestBatteryUnrestricted = { openBatteryOptimizationPrompt() },
                )
            }
        }
    }

    private fun applySystemBars(mode: AppThemeMode) {
        when (mode) {
            AppThemeMode.LIGHT -> enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()),
                navigationBarStyle = SystemBarStyle.light(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()),
            )
            AppThemeMode.OLED_BLACK -> enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(0xFF000000.toInt()),
                navigationBarStyle = SystemBarStyle.dark(0xFF000000.toInt()),
            )
            AppThemeMode.MATRIX -> enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(0xFF090D0B.toInt()),
                navigationBarStyle = SystemBarStyle.dark(0xFF090D0B.toInt()),
            )
        }
    }

    private fun launchSpeechInput() {
        try {
            speechLauncher.launch(VoiceManager.createSpeechInputIntent())
        } catch (_: Exception) {
            pendingVoiceCallback = null
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshSystemStatus()
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationPrompt() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "modelo"
            }
        }
        return uri.lastPathSegment ?: "modelo"
    }
}
