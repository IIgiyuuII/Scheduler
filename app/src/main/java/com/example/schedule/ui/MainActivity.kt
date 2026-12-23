package com.example.schedule.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.schedule.R
import java.time.ZoneId
import java.util.TimeZone

class MainActivity : ComponentActivity() {
    private val vm: EventViewModel by viewModels()

    // id события из виджета; -1 — открывать ничего не нужно
    private var openEventId by mutableLongStateOf(-1L)

    // Часовой пояс устройства: при смене пересобираем интерфейс, чтобы время показалось в новом поясе
    private var deviceZoneId by mutableStateOf(ZoneId.systemDefault().id)
    private val zoneReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshZone()
    }

    private fun refreshZone() {
        TimeZone.setDefault(null)   // сбросить кэш JVM и взять текущий пояс системы
        deviceZoneId = ZoneId.systemDefault().id
    }

    // Разрешения календаря
    private var calendarGranted by mutableStateOf(false)
    private var calendarDenied by mutableStateOf(false)   // отказ «навсегда»: диалог больше не покажут
    private val calendarPermissions =
        arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    private val calendarLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshCalendarAccess(afterRequest = true)
        }

    private fun hasCalendarPermission() = calendarPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun refreshCalendarAccess(afterRequest: Boolean = false) {
        calendarGranted = hasCalendarPermission()
        if (calendarGranted) {
            calendarDenied = false
        } else if (afterRequest) {
            // Если система больше не показывает диалог, остаётся только экран настроек
            calendarDenied = calendarPermissions.none { shouldShowRequestPermissionRationale(it) }
        }
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Только при первом запуске, чтобы после поворота экрана событие не открывалось снова
        if (savedInstanceState == null) openEventId = intent.getLongExtra("eventId", -1L)

        setContent {
            ScheduleTheme {
                key(deviceZoneId) { App(
                    vm = vm,
                    openEventId = openEventId,
                    onOpenHandled = { openEventId = -1L },
                    access = CalendarAccess(
                        granted = calendarGranted,
                        permanentlyDenied = calendarDenied,
                        onRequest = { calendarLauncher.launch(calendarPermissions) },
                        onOpenSettings = { openAppSettings() },
                    ),
                ) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshZone()
        ContextCompat.registerReceiver(
            this, zoneReceiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(zoneReceiver)
    }

    override fun onResume() {
        super.onResume()
        // Пользователь мог выдать или отозвать разрешение в настройках
        refreshCalendarAccess()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openEventId = intent.getLongExtra("eventId", -1L)
    }
}

private data class AppTab(val label: String, val icon: Int, val subtitle: String)

private val appTabs = listOf(
    AppTab("Добавить", R.drawable.ic_add, "Напишите событие обычной фразой"),
    AppTab("Повестка", R.drawable.ic_calendar, "Ваши события и напоминания"),
    AppTab("Календарь", R.drawable.ic_sync, "События из календаря телефона"),
)

@Composable
private fun App(vm: EventViewModel, openEventId: Long, onOpenHandled: () -> Unit, access: CalendarAccess) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isOnline = rememberIsOnline()
    val airplaneMode = rememberAirplaneMode()
    val offlineMessage = when {
        airplaneMode -> "Авиарежим включён. Приложение работает офлайн."
        !isOnline -> "Нет сети. Приложение работает офлайн."
        else -> null
    }

    LaunchedEffect(openEventId) { if (openEventId >= 0) tab = 1 }
    // Назад с «Повестки» и «Календаря» возвращает на экран ввода, а не закрывает приложение.
    BackHandler(enabled = tab != 0) { tab = 0 }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!isLandscape) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    appTabs.forEachIndexed { index, item ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { AppIcon(item.icon) },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        if (isLandscape) {
            Row(Modifier.padding(pad).fillMaxSize()) {
                NavigationRail(windowInsets = WindowInsets(0, 0, 0, 0)) {
                    appTabs.forEachIndexed { index, item ->
                        NavigationRailItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { AppIcon(item.icon) },
                            label = { Text(item.label) },
                        )
                    }
                }
                AppBody(
                    tab = tab,
                    vm = vm,
                    openEventId = openEventId,
                    onOpenHandled = onOpenHandled,
                    access = access,
                    compactHeader = true,
                    offlineMessage = offlineMessage,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            AppBody(
                tab = tab,
                vm = vm,
                openEventId = openEventId,
                onOpenHandled = onOpenHandled,
                access = access,
                compactHeader = false,
                offlineMessage = offlineMessage,
                modifier = Modifier.padding(pad).fillMaxSize(),
            )
        }
    }
}

@Composable
private fun AppBody(
    tab: Int,
    vm: EventViewModel,
    openEventId: Long,
    onOpenHandled: () -> Unit,
    access: CalendarAccess,
    compactHeader: Boolean,
    offlineMessage: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        AppHeader(
            title = "Помощник по расписанию",
            subtitle = appTabs[tab].subtitle,
            compact = compactHeader,
        )
        if (offlineMessage != null) OfflineBanner(offlineMessage)
        when (tab) {
            0 -> AddScreen(vm, access, Modifier.weight(1f))
            1 -> AgendaScreen(vm, openEventId, onOpenHandled, Modifier.weight(1f))
            else -> CalendarScreen(vm, access, Modifier.weight(1f))
        }
    }
}

@Composable
private fun OfflineBanner(message: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Banner(message, isError = false)
    }
}
