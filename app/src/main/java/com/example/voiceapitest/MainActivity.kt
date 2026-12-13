package com.example.voiceapitest

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.example.voiceapitest.protocol.ToolResult
import com.example.voiceapitest.ui.theme.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val voiceSession: VoiceSessionViewModel by viewModels()
    private val onToolCall: (UiToolCall) -> Unit = { call ->
        handleToolCall(call.name, call.arguments, call.callId)
    }
    private val readUiTree: suspend () -> String? = { triggerDumpAndWait("nav_host", 5_000L) }

    private val visionApiClient = VisionApiClient()

    private lateinit var navController: NavHostController

    private val _buttonsEnabled = MutableStateFlow(false)
    private val buttonsEnabled: StateFlow<Boolean> = _buttonsEnabled
    private var pendingConnect = false
    private var pendingSpeak = false

    private val expandableListViewModel: ExpandableListViewModel by viewModels()

    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            _buttonsEnabled.value = true
            val connect = pendingConnect
            val speak = pendingSpeak
            pendingConnect = false
            pendingSpeak = false
            if (connect) voiceSession.connect()
            if (speak) voiceSession.startSpeak()
        } else {
            pendingConnect = false
            pendingSpeak = false
            Log.w(LOG_TAG, "no permission for RECORD_AUDIO granted")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        voiceSession.attachUi(onToolCall, readUiTree)

        checkAccessibilityService()
        checkPermissions()
        collectUiTreeDump()

        setContent {
            AppTheme {
                navController = rememberNavController()
                val audioLevel by voiceSession.audioLevel.collectAsState()
                val buttonsEnabled by buttonsEnabled.collectAsState()
                val isConnected by voiceSession.isConnected.collectAsState()
                val isSpeakActive by voiceSession.isSpeakActive.collectAsState()
                val status by voiceSession.status.collectAsState()
                val lastTool by voiceSession.lastTool.collectAsState()
                val transcript by voiceSession.transcript.collectAsState()
                val userTranscript by voiceSession.userTranscript.collectAsState()
                val micHealth by voiceSession.micHealth.collectAsState()
                val halfDuplex by voiceSession.halfDuplex.collectAsState()

                MainScreen(
                    data = MainScreenData(
                        audioLevel = audioLevel,
                        buttonsEnabled = buttonsEnabled,
                        isConnected = isConnected,
                        isSpeakActive = isSpeakActive,
                        status = status,
                        lastTool = lastTool,
                        transcript = transcript,
                        userTranscript = userTranscript,
                        micHealth = micHealth,
                        halfDuplex = halfDuplex,
                    ),
                    navController = navController,
                    onConnectChange = ::onConnectChange,
                    onSpeakChange = ::onSpeakChange,
                    onDumpClick = { triggerDump("nav_host") },
                    onHalfDuplexChange = voiceSession::setHalfDuplex,
                )
            }
        }
    }

    private fun collectUiTreeDump() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                UiTreeRepository.uiTree.collect { uiTree ->
                    Log.d(LOG_TAG, "ui-tree chars=${uiTree.length}")
                }
            }
        }
    }

    private fun checkPermissions() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            _buttonsEnabled.value = true
        } else {
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun checkAccessibilityService() {
        if (!AccessibilityUtils.isAccessibilityServiceEnabled(
                this,
                UiTreeDumpService::class.java
            )
        ) {
            AlertDialog.Builder(this)
                .setTitle("Activate Accessibility Service")
                .setMessage("The app requires access to the accessibility service. Please enable it in the settings.")
                .setPositiveButton("Settings") { _, _ ->
                    AccessibilityUtils.openAccessibilitySettings(
                        this
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun triggerDump(dumpId: String? = null) {
        val intent = Intent(this, UiTreeDumpService::class.java)
            .apply {
                action = "DUMP_UI_TREE"
                if (dumpId != null) {
                    putExtra("dumpId", dumpId)
                }
            }
        startService(intent)
    }

    suspend fun triggerDumpAndWait(dumpId: String? = null, timeoutMs: Long = 5000L): String? {
        return awaitNextEmission(UiTreeRepository.uiTree, timeoutMs) {
            triggerDump(dumpId)
        }
    }

    private fun onConnectChange(enabled: Boolean) {
        if (enabled) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                voiceSession.connect()
            } else {
                pendingConnect = true
                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } else {
            pendingConnect = false
            voiceSession.disconnect()
        }
    }

    private fun onSpeakChange(enabled: Boolean) {
        if (enabled) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                voiceSession.startSpeak()
            } else {
                pendingSpeak = true
                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } else {
            pendingSpeak = false
            voiceSession.stopSpeak()
        }
    }

    private fun handleToolCall(name: String, args: JSONObject, callId: String) {
        when (name) {
            "analyze_ui_with_screenshot" -> {
                val userPrompt = args.optString(
                    "prompt",
                    "Analyze the app screenshot and describe its content briefly."
                )
                val bitmap = captureScreen()
                @SuppressLint("ThreadConstraint")
                val response = visionApiClient.analyzeImage(bitmap, userPrompt)
                voiceSession.sendToolCallResponse(ToolResult(callId = callId, output = response))
            }
            "analyze_ui_with_ui_tree" -> voiceSession.trackUiTree(callId)
            "navigate_to_screen" -> {
                val destination = args.getString("destination")
                val success = navigateToDestination(destination)
                val response = if (success) {
                    "successful navigation to screen: $destination."
                } else {
                    "screen: $destination could not be found."
                }
                voiceSession.sendToolCallResponse(ToolResult(callId = callId, output = response))
            }
            "goto_item" -> {
                val index = args.getInt("index")
                val result = gotoItem(index)
                result.scrollIndex?.let { expandableListViewModel.scrollToAndExpand(it) }
                voiceSession.sendToolCallResponse(ToolResult(callId = callId, output = result.output))
            }
            else -> voiceSession.sendToolCallResponse(
                ToolResult(callId = callId, output = "unknown tool: $name"),
            )
        }
    }

    private fun navigateToDestination(destination: String): Boolean {
        val screen = when (destination) {
            "home" -> Screen.Home
            "favorites" -> Screen.Favorites
            "settings" -> Screen.Settings
            "music" -> Screen.Music
            else -> null
        }
        val success = screen?.let {
            runOnUiThread { navController.navigate(it) }
            true
        } ?: false
        Log.i(LOG_TAG, "navigate success=$success")
        return success
    }

    private fun captureScreen(): Bitmap {
        val view: View = window.decorView.rootView
        val bitmap = createBitmap(view.width, view.height)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        return bitmap
    }

    override fun onStop() {
        disconnectVoiceSessionOnStop(isChangingConfigurations, voiceSession::disconnect)
        super.onStop()
    }

    override fun onDestroy() {
        voiceSession.detachUi(onToolCall, readUiTree)
        super.onDestroy()
    }

    companion object {
        private const val LOG_TAG = "MainActivity"
    }
}