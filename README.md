# Reminder Plus

Reminder Plus is an Android app for viewing incomplete Google Tasks and keeping them visible through reminders and a home screen widget.

## Features

- Connects to Google Tasks with the read-only Tasks scope.
- Shows incomplete tasks grouped as overdue, upcoming, and no due date.
- Runs a configurable reminder loop using Android alarms.
- Includes a home screen widget that shows overdue, due-today, and no-due-date tasks.
- Lets the widget refresh from Google Tasks by tapping the hidden hitbox around the `Todo:` label.
- Shows a small widget refresh status animation: `Refreshing.`, `Refreshing..`, `Refreshing...`, then `Updated`.

## Requirements

- Android Studio
- Android SDK with API 36 available
- Android device or emulator running Android 8.0+ / API 26+
- A Google Cloud project with the Google Tasks API enabled

## Google Tasks Setup

The app requests:

```text
https://www.googleapis.com/auth/tasks.readonly
```

To run Google sign-in successfully, configure an Android OAuth client in Google Cloud:

1. Enable the Google Tasks API.
2. Configure the OAuth consent screen.
3. Create an Android OAuth client.
4. Use this package name:

```text
com.example.reminderplus
```

5. Add the SHA-1 certificate fingerprint for the debug or release keystore you are using.

## Build

From the project root:

```powershell
.\gradlew.bat :app:assembleDebug
```

For a quick Kotlin/resource compile check:

```powershell
.\gradlew.bat :app:compileDebugKotlin
```

## Run

Open the project in Android Studio, select the `app` run configuration, and run it on a device or emulator.

In the app:

1. Tap `Connect Tasks`.
2. Grant Google Tasks access.
3. Use `Refresh` to reload tasks manually.
4. Add the ReminderPlus widget from the Android home screen widget picker.

## Widget Behavior

The widget displays up to three tasks from:

- overdue tasks
- tasks due today
- tasks with no due date

If more than three tasks match, the widget shows a `+N more` message. Tapping the widget background opens the app. Tapping the hidden refresh area around the `Todo:` label refreshes Google Tasks in the background.

## Project Structure

```text
app/src/main/java/com/example/reminderplus/
  MainActivity.kt        Main Compose UI, Google Tasks API, alarm scheduling
  ReminderWidget.kt      App widget rendering and widget refresh action

app/src/main/res/layout/
  reminder_widget.xml    Widget layout

app/src/main/res/drawable/
  ic_launcher_*.xml      Adaptive app icon artwork
```

## Notes

- `local.properties`, Gradle build outputs, and local IDE state are ignored by Git.
- The app uses `SCHEDULE_EXACT_ALARM` so reminder timing can be more reliable on supported Android versions.
- The app stores a local cache of fetched tasks so reminders and the widget can continue showing recent data between refreshes.
