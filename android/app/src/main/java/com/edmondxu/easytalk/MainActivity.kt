package com.edmondxu.easytalk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) {
            Session.start()
        } else {
            Session.errorMessage = "没有麦克风权限：请到 手机设置 → 应用 → EasyTalk → 权限，打开麦克风"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyTalkTheme {
                App(
                    onStart = ::startListening,
                    onSignIn = { url ->
                        startActivity(Intent(this, SignInActivity::class.java).putExtra(SignInActivity.EXTRA_URL, url))
                    },
                )
            }
        }
    }

    /** Ask for the microphone (and, on Android 13+, notifications for the listening notice), then start. */
    private fun startListening() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val need = ArrayList<String>()
        if (!mic) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (mic && need.isEmpty()) {
            Session.start()
        } else if (mic) {
            Session.start()
            permissions.launch(need.toTypedArray())
        } else {
            permissions.launch(need.toTypedArray())
        }
    }
}

/** English (their-language) text colour, bright enough on both themes. */
val EnglishBlue: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFF60A5FA) else Color(0xFF1D4ED8)

@Composable
fun EasyTalkTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFF3B82F6), secondary = Color(0xFF22C55E))
    } else {
        lightColorScheme(primary = Color(0xFF2563EB), secondary = Color(0xFF16A34A))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

sealed class Screen {
    object Main : Screen()
    object Settings : Screen()
    object Meetings : Screen()
    class Ask(val item: AskItem) : Screen()
    class Minutes(val id: String) : Screen()
}

@Composable
fun App(onStart: () -> Unit, onSignIn: (String) -> Unit) {
    // Each module is its own tab; only the ChatGPT sign-in is shared.
    var tab by remember { mutableStateOf(Prefs.tab) }
    var stack by remember { mutableStateOf<List<Screen>>(listOf(Screen.Main)) }
    val push: (Screen) -> Unit = { s -> stack = stack + s }
    val pop: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(enabled = tab == "talk" && stack.size > 1) { pop() }

    val toOpen = Session.minutesToOpen
    LaunchedEffect(toOpen) {
        if (toOpen != null) {
            tab = "talk"
            push(Screen.Minutes(toOpen))
            Session.minutesToOpen = null
        }
    }

    // Keep the screen on while listening.
    val view = LocalView.current
    val running = Session.running
    LaunchedEffect(running) { view.keepScreenOn = running }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == "plan") {
                PlanScreen()
            } else {
                when (val screen = stack.last()) {
                    is Screen.Main -> MainScreen(
                        onStart = onStart,
                        onSettings = { push(Screen.Settings) },
                        onAsk = { push(Screen.Ask(it)) },
                        onMeetings = { push(Screen.Meetings) },
                    )
                    is Screen.Settings -> SettingsScreen(onDone = { Session.reloadLanguages(); pop() }, onSignIn = onSignIn)
                    is Screen.Ask -> AskScreen(screen.item, onDone = pop)
                    is Screen.Minutes -> MinutesScreen(screen.id, onDone = pop)
                    is Screen.Meetings -> MeetingsScreen(onOpen = { push(Screen.Minutes(it)) }, onDone = pop)
                }
            }
        }
        if (tab == "plan" || stack.size == 1) {
            NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
                NavigationBarItem(
                    selected = tab == "talk",
                    onClick = { tab = "talk"; Prefs.tab = "talk" },
                    icon = { Text("💬", fontSize = 20.sp) },
                    label = { Text("EasyTalk") },
                )
                NavigationBarItem(
                    selected = tab == "plan",
                    onClick = { tab = "plan"; Prefs.tab = "plan" },
                    icon = { Text("🎓", fontSize = 20.sp) },
                    label = { Text("学习计划") },
                )
            }
        }
    }
}

/** Share text with another app (WeChat, Notes, email…). */
fun shareText(context: Context, text: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(i, null))
}
