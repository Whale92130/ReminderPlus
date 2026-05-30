package com.example.reminderplus

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.reminderplus.ui.theme.ReminderPlusTheme
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TASKS_READONLY_SCOPE =
    "https://www.googleapis.com/auth/tasks.readonly"

private const val FIVE_MINUTE_ALARM_ACTION =
    "com.example.reminderplus.ACTION_FIVE_MINUTE_GOOGLE_TASKS_REMINDER"

private const val DEFAULT_REMINDER_INTERVAL_MINUTES = 5

enum class AppScreen {
    Tasks,
    Settings
}

class MainActivity : ComponentActivity() {

    private val tasks = mutableStateListOf<GoogleTaskItem>()

    private var statusText by mutableStateOf(
        "Connect Google Tasks to load your current incomplete tasks."
    )

    private var isLoading by mutableStateOf(false)

    private var selectedScreen by mutableStateOf(AppScreen.Tasks)

    private var reminderIntervalMinutes by mutableStateOf(
        DEFAULT_REMINDER_INTERVAL_MINUTES
    )

    private var lastRefreshedText by mutableStateOf("Last refreshed: Never")

    private var syncStateText by mutableStateOf("Sync: Not connected")

    private val authorizationLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            val data = result.data

            if (data == null) {
                statusText = "Google Tasks authorization was canceled."
                syncStateText = "Sync: Authorization canceled"
                return@registerForActivityResult
            }

            try {
                val authorizationResult =
                    Identity.getAuthorizationClient(this)
                        .getAuthorizationResultFromIntent(data)

                val accessToken = authorizationResult.accessToken

                if (accessToken.isNullOrBlank()) {
                    statusText =
                        "Authorization succeeded, but no access token was returned."
                    syncStateText = "Sync: Token missing"
                    return@registerForActivityResult
                }

                ReminderSettings.setReminderLoopEnabled(this, true)
                ReminderAlarmScheduler.scheduleNext(this)
                ReminderAlarmScheduler.requestExactAlarmPermissionIfNeeded(this)

                loadTasksFromGoogle(accessToken)
            } catch (e: ApiException) {
                statusText = "Google Tasks authorization failed: ${e.message}"
                syncStateText = "Sync: Authorization failed"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        refreshSettingsState()

        setContent {
            ReminderPlusTheme {
                ReminderPlusApp(
                    selectedScreen = selectedScreen,
                    tasks = tasks,
                    statusText = statusText,
                    isLoading = isLoading,
                    reminderIntervalMinutes = reminderIntervalMinutes,
                    lastRefreshedText = lastRefreshedText,
                    syncStateText = syncStateText,
                    onConnectClick = {
                        requestGoogleTasksAuthorization(showResolution = true)
                    },
                    onRefreshClick = {
                        requestGoogleTasksAuthorization(showResolution = false)
                    },
                    onEnableExactAlarmsClick = {
                        ReminderAlarmScheduler.requestExactAlarmPermissionIfNeeded(this)
                    },
                    onSettingsClick = {
                        selectedScreen = AppScreen.Settings
                    },
                    onBackToTasksClick = {
                        selectedScreen = AppScreen.Tasks
                    },
                    onReminderIntervalChange = { minutes ->
                        ReminderSettings.setReminderIntervalMinutes(this, minutes)
                        reminderIntervalMinutes =
                            ReminderSettings.getReminderIntervalMinutes(this)
                        statusText =
                            "Reminder interval set to every ${reminderIntervalMinutes} minutes."
                        syncStateText = "Sync: Settings updated"

                        if (ReminderSettings.isReminderLoopEnabled(this)) {
                            ReminderAlarmScheduler.scheduleNext(this)
                        }
                    }
                )
            }
        }

        requestGoogleTasksAuthorization(showResolution = false)

        if (ReminderSettings.isReminderLoopEnabled(this)) {
            ReminderAlarmScheduler.scheduleNext(this)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSettingsState()

        if (ReminderSettings.isReminderLoopEnabled(this)) {
            ReminderAlarmScheduler.scheduleNext(this)
        }

        ReminderWidgetUpdater.updateAll(this)
    }

    private fun refreshSettingsState() {
        reminderIntervalMinutes =
            ReminderSettings.getReminderIntervalMinutes(this)
        lastRefreshedText =
            formatLastRefreshed(TaskCache.getLastRefreshedMillis(this))
    }

    private fun requestGoogleTasksAuthorization(showResolution: Boolean) {
        isLoading = true
        statusText = "Checking Google Tasks access..."
        syncStateText = "Sync: Checking access"

        val request = GoogleTasksAuthorization.buildRequest()

        Identity.getAuthorizationClient(this)
            .authorize(request)
            .addOnSuccessListener { authorizationResult ->
                if (authorizationResult.hasResolution()) {
                    isLoading = false

                    if (showResolution) {
                        val pendingIntent = authorizationResult.pendingIntent

                        if (pendingIntent != null) {
                            authorizationLauncher.launch(
                                IntentSenderRequest.Builder(
                                    pendingIntent.intentSender
                                ).build()
                            )
                        } else {
                            statusText =
                                "Google Tasks needs authorization, but no prompt was available."
                        }
                    } else {
                        statusText =
                            "Tap Connect Tasks to grant Google Tasks access."
                        syncStateText = "Sync: Needs Google Tasks access"
                    }
                } else {
                    val accessToken = authorizationResult.accessToken

                    if (accessToken.isNullOrBlank()) {
                        isLoading = false
                        statusText =
                            "Google Tasks access was granted, but no token was returned."
                        syncStateText = "Sync: Token missing"
                    } else {
                        ReminderSettings.setReminderLoopEnabled(this, true)
                        ReminderAlarmScheduler.scheduleNext(this)

                        loadTasksFromGoogle(accessToken)
                    }
                }
            }
            .addOnFailureListener { error ->
                isLoading = false
                statusText =
                    "Could not check Google Tasks access: ${error.message}"
                syncStateText = "Sync: Access check failed"
            }
    }

    private fun loadTasksFromGoogle(accessToken: String) {
        isLoading = true
        statusText = "Loading incomplete Google Tasks..."
        syncStateText = "Sync: Loading"

        Thread {
            try {
                val fetchedTasks =
                    GoogleTasksApi.fetchIncompleteTasks(accessToken)

                TaskCache.saveTasks(this, fetchedTasks)

                runOnUiThread {
                    tasks.clear()
                    tasks.addAll(fetchedTasks)

                    statusText =
                        if (fetchedTasks.isEmpty()) {
                            "No incomplete Google Tasks found."
                        } else {
                            "Loaded ${fetchedTasks.size} incomplete Google Tasks. Reminders are active."
                        }

                    lastRefreshedText =
                        formatLastRefreshed(TaskCache.getLastRefreshedMillis(this))
                    syncStateText = "Sync: Up to date"
                    isLoading = false
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isLoading = false
                    statusText =
                        "Failed to load Google Tasks: ${e.message}"
                    syncStateText = "Sync: Error"
                }
            }
        }.start()
    }
}

private fun formatLastRefreshed(lastRefreshedMillis: Long): String {
    if (lastRefreshedMillis <= 0L) {
        return "Last refreshed: Never"
    }

    val formatter =
        java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a")

    val formatted =
        java.time.Instant.ofEpochMilli(lastRefreshedMillis)
            .atZone(java.time.ZoneId.systemDefault())
            .format(formatter)

    return "Last refreshed: $formatted"
}

data class GoogleTaskItem(
    val id: String,
    val title: String,
    val taskListTitle: String,
    val dueDate: String? // Full ISO-8601 string from Google
) {
    fun isOverdue(): Boolean {
        if (dueDate == null) return false
        return try {
            val dt = java.time.OffsetDateTime.parse(dueDate)
            if (isDateOnlyDueDate(dt)) {
                dt.toLocalDate().isAfter(java.time.LocalDate.now()).not()
            } else {
                dt.toInstant().isBefore(java.time.Instant.now())
            }
        } catch (_: Exception) {
            dueDate.take(10) <= java.time.LocalDate.now().toString()
        }
    }

    fun isDueToday(): Boolean {
        if (dueDate == null) return false
        return try {
            val dt = java.time.OffsetDateTime.parse(dueDate)
            val localDate =
                if (isDateOnlyDueDate(dt)) {
                    dt.toLocalDate()
                } else {
                    dt.atZoneSameInstant(java.time.ZoneId.systemDefault())
                        .toLocalDate()
                }

            localDate.isEqual(java.time.LocalDate.now())
        } catch (_: Exception) {
            dueDate.take(10) == java.time.LocalDate.now().toString()
        }
    }

    fun displayDueDate(): String? {
        if (dueDate == null) return null
        return try {
            val dt = java.time.OffsetDateTime.parse(dueDate)
            if (isDateOnlyDueDate(dt)) {
                val formatter =
                    java.time.format.DateTimeFormatter.ofPattern("MMM d")
                dt.toLocalDate().format(formatter)
            } else {
                val formatter =
                    java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a")
                dt.atZoneSameInstant(java.time.ZoneId.systemDefault()).format(formatter)
            }
        } catch (_: Exception) {
            dueDate.take(10)
        }
    }

    fun hasDueTime(): Boolean {
        if (dueDate == null) return false
        return try {
            val dt = java.time.OffsetDateTime.parse(dueDate)
            !isDateOnlyDueDate(dt)
        } catch (_: Exception) {
            false
        }
    }

    fun dueSortMillis(): Long {
        if (dueDate == null) return Long.MAX_VALUE
        return try {
            val dt = java.time.OffsetDateTime.parse(dueDate)
            if (isDateOnlyDueDate(dt)) {
                dt.toLocalDate()
                    .atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            } else {
                dt.toInstant().toEpochMilli()
            }
        } catch (_: Exception) {
            try {
                java.time.LocalDate.parse(dueDate.take(10))
                    .atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            } catch (_: Exception) {
                Long.MAX_VALUE
            }
        }
    }

    private fun isDateOnlyDueDate(dt: java.time.OffsetDateTime): Boolean {
        return dt.hour == 0 &&
            dt.minute == 0 &&
            dt.second == 0 &&
            dt.nano == 0 &&
            dt.offset == java.time.ZoneOffset.UTC
    }
}

data class GoogleTaskListItem(
    val id: String,
    val title: String
)

object ReminderSettings {

    private const val PREFS_NAME = "reminder_plus_settings"
    private const val KEY_REMINDER_LOOP_ENABLED = "reminder_loop_enabled"
    private const val KEY_REMINDER_INTERVAL_MINUTES =
        "reminder_interval_minutes"

    val supportedReminderIntervals = listOf(5, 10, 15, 30, 60)

    fun setReminderLoopEnabled(
        context: Context,
        enabled: Boolean
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REMINDER_LOOP_ENABLED, enabled)
            .apply()
    }

    fun isReminderLoopEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REMINDER_LOOP_ENABLED, false)
    }

    fun setReminderIntervalMinutes(
        context: Context,
        minutes: Int
    ) {
        val safeMinutes =
            if (minutes in supportedReminderIntervals) {
                minutes
            } else {
                DEFAULT_REMINDER_INTERVAL_MINUTES
            }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_REMINDER_INTERVAL_MINUTES, safeMinutes)
            .apply()
    }

    fun getReminderIntervalMinutes(context: Context): Int {
        val savedMinutes =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(
                    KEY_REMINDER_INTERVAL_MINUTES,
                    DEFAULT_REMINDER_INTERVAL_MINUTES
                )

        return if (savedMinutes in supportedReminderIntervals) {
            savedMinutes
        } else {
            DEFAULT_REMINDER_INTERVAL_MINUTES
        }
    }
}

object TaskCache {

    private const val PREFS_NAME = "google_tasks_cache"
    private const val KEY_TASKS_JSON = "cached_tasks_json"
    private const val KEY_LAST_REFRESHED_MS = "last_refreshed_ms"

    fun saveTasks(
        context: Context,
        tasks: List<GoogleTaskItem>
    ) {
        val array = JSONArray()

        tasks.forEach { task ->
            val obj = JSONObject().apply {
                put("id", task.id)
                put("title", task.title)
                put("taskListTitle", task.taskListTitle)
                put("dueDate", task.dueDate ?: "")
            }

            array.put(obj)
        }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TASKS_JSON, array.toString())
            .putLong(KEY_LAST_REFRESHED_MS, System.currentTimeMillis())
            .apply()

        ReminderWidgetUpdater.updateAll(context)
    }

    fun getLastRefreshedMillis(context: Context): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_REFRESHED_MS, 0L)
    }

    fun loadTasksAnyAge(context: Context): List<GoogleTaskItem> {
        val prefs =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val rawJson =
            prefs.getString(KEY_TASKS_JSON, "[]") ?: "[]"

        return try {
            val array = JSONArray(rawJson)
            val tasks = mutableListOf<GoogleTaskItem>()

            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)

                val id = obj.optString("id")
                if (id.isBlank()) continue

                tasks.add(
                    GoogleTaskItem(
                        id = id,
                        title = obj.optString("title", "(Untitled Task)"),
                        taskListTitle =
                            obj.optString("taskListTitle", "Unknown List"),
                        dueDate =
                            obj.optString("dueDate")
                                .takeIf { it.isNotBlank() }
                    )
                )
            }

            tasks
        } catch (_: Exception) {
            emptyList()
        }
    }
}

object GoogleTasksAuthorization {

    fun buildRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(
                    Scope(TASKS_READONLY_SCOPE)
                )
            )
            .build()
    }

    fun getAccessTokenBlocking(context: Context): String? {
        return try {
            val authorizationResult: AuthorizationResult =
                Tasks.await(
                    Identity.getAuthorizationClient(context)
                        .authorize(buildRequest())
                )

            if (authorizationResult.hasResolution()) {
                null
            } else {
                authorizationResult.accessToken
            }
        } catch (_: Exception) {
            null
        }
    }
}

object GoogleTasksApi {

    fun fetchIncompleteTasks(accessToken: String): List<GoogleTaskItem> {
        val taskLists = fetchTaskLists(accessToken)
        val allTasks = mutableListOf<GoogleTaskItem>()

        taskLists.forEach { taskList ->
            allTasks.addAll(
                fetchTasksForList(
                    accessToken = accessToken,
                    taskList = taskList
                )
            )
        }

        return allTasks.sortedWith(
            compareBy<GoogleTaskItem> { it.dueSortMillis() }
                .thenBy { it.taskListTitle.lowercase() }
                .thenBy { it.title.lowercase() }
        )
    }

    private fun fetchTaskLists(accessToken: String): List<GoogleTaskListItem> {
        val result = mutableListOf<GoogleTaskListItem>()
        var pageToken: String? = null

        do {
            val url = buildString {
                append("https://tasks.googleapis.com/tasks/v1/users/@me/lists")
                append("?maxResults=1000")

                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=")
                    append(urlEncode(pageToken!!))
                }
            }

            val json = getJson(url, accessToken)
            val items = json.optJSONArray("items") ?: JSONArray()

            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)

                val id = item.optString("id")
                val title = item.optString("title", "Untitled List")

                if (id.isNotBlank()) {
                    result.add(
                        GoogleTaskListItem(
                            id = id,
                            title = title
                        )
                    )
                }
            }

            pageToken =
                json.optString("nextPageToken")
                    .takeIf { it.isNotBlank() }

        } while (pageToken != null)

        return result
    }

    private fun fetchTasksForList(
        accessToken: String,
        taskList: GoogleTaskListItem
    ): List<GoogleTaskItem> {
        val result = mutableListOf<GoogleTaskItem>()
        var pageToken: String? = null

        do {
            val encodedTaskListId = Uri.encode(taskList.id)

            val url = buildString {
                append("https://tasks.googleapis.com/tasks/v1/lists/")
                append(encodedTaskListId)
                append("/tasks")
                append("?showCompleted=false")
                append("&showDeleted=false")
                append("&showAssigned=true")
                append("&maxResults=100")

                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=")
                    append(urlEncode(pageToken!!))
                }
            }

            val json = getJson(url, accessToken)
            val items = json.optJSONArray("items") ?: JSONArray()

            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)

                val status = item.optString("status", "")
                if (status == "completed") {
                    continue
                }

                val id = item.optString("id")
                val rawTitle = item.optString("title", "")

                val title =
                    if (rawTitle.isBlank()) {
                        "(Untitled Task)"
                    } else {
                        rawTitle
                    }

                val rawDue = item.optString("due", "")
                val dueDate = if (rawDue.isBlank()) null else rawDue

                if (id.isNotBlank()) {
                    result.add(
                        GoogleTaskItem(
                            id = id,
                            title = title,
                            taskListTitle = taskList.title,
                            dueDate = dueDate
                        )
                    )
                }
            }

            pageToken =
                json.optString("nextPageToken")
                    .takeIf { it.isNotBlank() }

        } while (pageToken != null)

        return result
    }

    private fun getJson(
        urlString: String,
        accessToken: String
    ): JSONObject {
        val connection =
            URL(urlString).openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty(
                "Authorization",
                "Bearer $accessToken"
            )
            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            val responseCode = connection.responseCode

            val responseBody =
                if (responseCode in 200..299) {
                    connection.inputStream
                        .bufferedReader()
                        .use { it.readText() }
                } else {
                    connection.errorStream
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        ?: "No error body"
                }

            if (responseCode !in 200..299) {
                throw IOException("HTTP $responseCode: $responseBody")
            }

            return JSONObject(responseBody)
        } finally {
            connection.disconnect()
        }
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
    }
}

object ReminderAlarmScheduler {

    private const val FIVE_MINUTE_ALARM_REQUEST_CODE = 5050

    fun scheduleNext(context: Context) {
        if (!ReminderSettings.isReminderLoopEnabled(context)) {
            return
        }

        val alarmManager =
            context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val intent =
            Intent(context, FiveMinuteReminderReceiver::class.java).apply {
                action = FIVE_MINUTE_ALARM_ACTION
            }

        val pendingIntent =
            PendingIntent.getBroadcast(
                context,
                FIVE_MINUTE_ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val intervalMillis =
            ReminderSettings.getReminderIntervalMinutes(context) * 60_000L

        val triggerAtMillis =
            System.currentTimeMillis() + intervalMillis

        alarmManager.cancel(pendingIntent)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
        }
    }

    fun requestExactAlarmPermissionIfNeeded(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager =
                context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

            if (!alarmManager.canScheduleExactAlarms()) {
                val intent =
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                try {
                    context.startActivity(intent)
                } catch (_: Exception) {
                    // Some devices may not expose this settings page.
                }
            }
        }
    }
}

class FiveMinuteReminderReceiver : BroadcastReceiver() {

    override fun onReceive(
        context: Context,
        intent: Intent?
    ) {
        if (intent?.action != FIVE_MINUTE_ALARM_ACTION) {
            return
        }

        ReminderAlarmScheduler.scheduleNext(context)

        val cachedTasks =
            TaskCache.loadTasksAnyAge(context)

        ReminderWidgetUpdater.updateAll(context)

        val pendingResult = goAsync()

        Thread {
            try {
                GoogleTasksBackgroundRefresher.refreshCacheFromApi(context)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }
}

class ReminderBootReceiver : BroadcastReceiver() {

    override fun onReceive(
        context: Context,
        intent: Intent?
    ) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            ReminderAlarmScheduler.scheduleNext(context)
        }
    }
}

object GoogleTasksBackgroundRefresher {

    fun refreshCacheFromApi(context: Context) {
        val accessToken =
            GoogleTasksAuthorization.getAccessTokenBlocking(context)
                ?: return

        try {
            val freshTasks =
                GoogleTasksApi.fetchIncompleteTasks(accessToken)

            TaskCache.saveTasks(context, freshTasks)
        } catch (_: Exception) {
            // If the API refresh fails once, the cached tasks still keep reminders working.
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderPlusApp(
    selectedScreen: AppScreen,
    tasks: List<GoogleTaskItem>,
    statusText: String,
    isLoading: Boolean,
    reminderIntervalMinutes: Int,
    lastRefreshedText: String,
    syncStateText: String,
    onConnectClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onEnableExactAlarmsClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onBackToTasksClick: () -> Unit,
    onReminderIntervalChange: (Int) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectedScreen == AppScreen.Settings) {
                            "Settings"
                        } else {
                            "ReminderPlus"
                        }
                    )
                }
            )
        },
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        if (selectedScreen == AppScreen.Settings) {
            ReminderSettingsScreen(
                reminderIntervalMinutes = reminderIntervalMinutes,
                onReminderIntervalChange = onReminderIntervalChange,
                onBackToTasksClick = onBackToTasksClick,
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(16.dp)
                    .fillMaxSize()
            )
        } else {
            ReminderTasksScreen(
                tasks = tasks,
                statusText = statusText,
                isLoading = isLoading,
                reminderIntervalMinutes = reminderIntervalMinutes,
                lastRefreshedText = lastRefreshedText,
                syncStateText = syncStateText,
                onConnectClick = onConnectClick,
                onRefreshClick = onRefreshClick,
                onEnableExactAlarmsClick = onEnableExactAlarmsClick,
                onSettingsClick = onSettingsClick,
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(16.dp)
                    .fillMaxSize()
            )
        }
    }
}

@Composable
fun ReminderTasksScreen(
    tasks: List<GoogleTaskItem>,
    statusText: String,
    isLoading: Boolean,
    reminderIntervalMinutes: Int,
    lastRefreshedText: String,
    syncStateText: String,
    onConnectClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onEnableExactAlarmsClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = "Google Tasks reminders",
            style = MaterialTheme.typography.titleLarge
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "The app reads your incomplete Google Tasks and reminds you on your selected interval.",
            style = MaterialTheme.typography.bodyMedium
        )

        Spacer(modifier = Modifier.height(14.dp))

        Card(
            colors = CardDefaults.cardColors(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp)
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyLarge
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = syncStateText,
                    style = MaterialTheme.typography.bodyMedium
                )

                Text(
                    text = lastRefreshedText,
                    style = MaterialTheme.typography.bodyMedium
                )

                Text(
                    text = "Reminder interval: every $reminderIntervalMinutes minutes",
                    style = MaterialTheme.typography.bodyMedium
                )

                if (isLoading) {
                    Spacer(modifier = Modifier.height(12.dp))
                    CircularProgressIndicator()
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = onConnectClick,
                modifier = Modifier.weight(1f)
            ) {
                Text("Connect Tasks")
            }

            OutlinedButton(
                onClick = onRefreshClick,
                modifier = Modifier.weight(1f)
            ) {
                Text("Refresh")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onSettingsClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Settings")
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onEnableExactAlarmsClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Enable Reliable Timing")
        }

        Spacer(modifier = Modifier.height(18.dp))

        HorizontalDivider()

        Spacer(modifier = Modifier.height(14.dp))

        val overdueTasks =
            tasks.filter { it.isOverdue() }
                .sortedBy { it.dueSortMillis() }
        val upcomingTasks =
            tasks.filter {
                it.dueDate != null && !it.isOverdue()
            }
                .sortedBy { it.dueSortMillis() }
        val noDateTasks =
            tasks.filter { it.dueDate == null }
                .sortedBy { it.title.lowercase() }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (overdueTasks.isNotEmpty()) {
                item {
                    SectionHeader("Overdue", MaterialTheme.colorScheme.error)
                }
                items(overdueTasks) { GoogleTaskCard(it) }
            }

            if (upcomingTasks.isNotEmpty()) {
                item {
                    SectionHeader("Upcoming", MaterialTheme.colorScheme.secondary)
                }
                items(upcomingTasks) { GoogleTaskCard(it) }
            }

            if (noDateTasks.isNotEmpty()) {
                item {
                    SectionHeader("No Due Date", MaterialTheme.colorScheme.outline)
                }
                items(noDateTasks) { GoogleTaskCard(it) }
            }

            if (tasks.isEmpty()) {
                item {
                    Text(
                        text = "No incomplete Google Tasks found.",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun ReminderSettingsScreen(
    reminderIntervalMinutes: Int,
    onReminderIntervalChange: (Int) -> Unit,
    onBackToTasksClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = "Reminder interval",
            style = MaterialTheme.typography.titleLarge
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Choose how often Reminder Plus checks and reminds you about incomplete Google Tasks.",
            style = MaterialTheme.typography.bodyMedium
        )

        Spacer(modifier = Modifier.height(16.dp))

        ReminderSettings.supportedReminderIntervals.forEach { minutes ->
            val selected = minutes == reminderIntervalMinutes

            if (selected) {
                Button(
                    onClick = { onReminderIntervalChange(minutes) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Every $minutes minutes")
                }
            } else {
                OutlinedButton(
                    onClick = { onReminderIntervalChange(minutes) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Every $minutes minutes")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onBackToTasksClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Back to tasks")
        }
    }
}

@Composable
fun SectionHeader(title: String, color: androidx.compose.ui.graphics.Color) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = color
        )
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp), thickness = 1.dp, color = color.copy(alpha = 0.3f))
    }
}

@Composable
fun GoogleTaskCard(task: GoogleTaskItem) {
    Card(
        colors = CardDefaults.cardColors(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = task.title,
                style = MaterialTheme.typography.titleMedium
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "List: ${task.taskListTitle}",
                style = MaterialTheme.typography.bodyMedium
            )

            if (!task.dueDate.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "Due: ${task.displayDueDate()}",
                    style = MaterialTheme.typography.bodyMedium
                )

                if (!task.hasDueTime()) {
                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = "Time unavailable from Google Tasks API",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
