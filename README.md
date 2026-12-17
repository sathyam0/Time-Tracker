# Time Tracker

A desktop timer for people with ADHD that logs how long each task really takes, so you can stop guessing.

![Time Tracker on macOS, set to a 5 second timer for a task called Reading, with the sync status showing Synced](docs/app-macos.png)

## Why

Many people with ADHD have time blindness: they can't rely on an internal clock to tell how long a task will take or how much time has passed. Washing up "takes five minutes" until it takes forty. Plans built on those guesses fall apart.

Time Tracker hands the clock to the computer. You time a task once, and then again the next time you do it. Every session goes into a spreadsheet that works out how long each task takes on average. After a few rounds, "how long does this take?" has a real answer: a number from your own history in place of a guess. Seeing those numbers again and again can also help your own sense of time catch up.

## How it works

You type what you're working on, start a stopwatch or a countdown, and stop when you're done. There's nothing to fill in afterwards. Each session is saved on your computer first and then added to a "Time Tracker" spreadsheet in your Google Drive (Google Sheets). The Log tab has one row per session. The Summary tab shows, for every task, the total time, the number of sessions, the average session length, and the time spent this week and this month, with a chart.

Three short timer sessions for the same task, as they appear on the Log tab:

![The Log tab with three timer sessions for Reading on Thu 17 Dec 2026, each 0:00:05](docs/sheet-log.png)

The app works without Google. If you never connect, sessions stay in `~/.timetracker/sessions.tsv`.

## Install

Download the installer for your computer from the [Releases page](https://github.com/sathyam0/Time-Tracker/releases). Each one includes its own Java, so you don't need to install anything else, and Connect Google works with no setup.

The installers aren't signed with a paid developer certificate, so macOS and Windows warn you the first time. The steps below include getting past that.

### macOS (Apple silicon)

1. Download `Time Tracker-1.0.0.dmg` and open it.
2. Drag Time Tracker into the Applications folder.
3. Open Time Tracker from Applications. macOS will say it can't check the app for malicious software. Click Done.
4. Open System Settings, go to Privacy & Security, scroll down to the message about Time Tracker, and click Open Anyway. Confirm with your password.

From then on it opens normally. This build doesn't run on Intel Macs.

### Windows

1. Download `Time Tracker-1.0.0.msi` and open it.
2. If a blue "Windows protected your PC" box appears, click More info, then Run anyway.
3. Follow the installer. You can choose the folder, and it adds Time Tracker to the Start menu and the desktop.

### Linux (Ubuntu 24.04 or newer)

1. Download `time-tracker_1.0.0_amd64.deb`.
2. In a terminal, in the folder you downloaded it to, run:

   ```sh
   sudo apt install ./time-tracker_1.0.0_amd64.deb
   ```

3. Start Time Tracker from your applications menu.

### After installing

Click Connect Google at the bottom of the window if you want your sessions in a spreadsheet. You can also skip it and keep everything on your computer.

To uninstall, drag the app to the Trash on macOS, remove it under Settings, Apps on Windows, or run `sudo apt remove time-tracker` on Linux. Your sessions stay in the `.timetracker` folder in your home folder, and the spreadsheet stays in your Google Drive, until you delete them.

## Running from source

You need JDK 21. Everything else comes through the Gradle wrapper.

```sh
./gradlew run     # start the app
./gradlew test    # run the tests
```

Keyboard:

| Key | Does |
|---|---|
| Enter | Start, pause or resume |
| Esc | Stop |
| Ctrl+1 / Ctrl+2 (Cmd on macOS) | Stopwatch / Timer |
| Up / Down in the task field | Cycle through matching past task names |

The timer takes digits like a phone timer, filling from the right: `5` is 5 seconds, `500` is 5 minutes, `13000` is 1 hour 30 minutes. Click the time to edit it. The old value turns grey until you type.

To replace the finish animation with a plain fade, put `reduceMotion=true` in `~/.timetracker/config.properties`.

## Connecting Google

Click Connect Google at the bottom of the window. Your browser opens Google's sign-in page, and when you approve, the app creates a spreadsheet called "Time Tracker" in your Drive and sends every session saved so far.

The app asks only for the `drive.file` scope, which lets it see files it created and nothing else in your Drive. The sign-in token is stored in `~/.timetracker/tokens`, a folder only your user can read. Disconnect (from the sync status menu) revokes the token and deletes it.

If you delete the sheet or move it to the Bin, the app makes a new one and sends all your sessions again.

### Setting up the OAuth client (developers only)

People using a packaged build do nothing here. To run from source with Google sync, you need your own OAuth client once:

1. At console.cloud.google.com, create a project.
2. Under APIs & Services, Library, enable the Google Sheets API and the Google Drive API. Drive is only used to notice a sheet in the Bin.
3. Under Google Auth Platform, Get started, enter an app name and support email and set Audience to External.
4. Under Data access, add `https://www.googleapis.com/auth/drive.file`.
5. Under Clients, create a client of type Desktop app and download its JSON. Save it as `~/.timetracker/oauth-client.json`.
6. Under Audience, publish the app to In production. In Testing mode Google expires sign-ins after 7 days. `drive.file` is a non-sensitive scope, so publishing needs no Google review.

The app looks for the client file inside the packaged app first (`src/main/resources/tracker/oauth-client.json`, which is gitignored) and then in `~/.timetracker`. If it finds neither, the app still runs and Connect Google is greyed out.

To build an installer for the system you're on (`.dmg`, `.msi` or `.deb`):

```sh
./gradlew jpackage -PappVersion=1.0.0
```

The result is in `build/jpackage/out`. GitHub Actions builds all three when a tag like `v1.0.0` is pushed (`.github/workflows/installers.yml`). It puts the OAuth client into the app from the repository secret `GOOGLE_OAUTH_CLIENT`.

## How it's built

Java 21, JavaFX 21 and the official Google Sheets client. There are no other runtime dependencies.

```
core/      Session, RunningSession, TaskNames      timing and names, plain Java
storage/   LocalStore                              files in ~/.timetracker
sync/      SessionLog, GoogleSheetsLog,            sending sessions to Google
           GoogleSignIn, Syncer
ui/        App, MainView, TaskField, ClockDigits,  the window
           Chime, FinishAnimation
```

`core` imports nothing from JavaFX, Google or the other packages. A test (`CoreIsolationTest`) reads the source files and fails the build if that changes. The UI never calls Google directly; it asks `Syncer`, which runs on its own thread.

## Design decisions

### Elapsed time comes from timestamps

`RunningSession` stores when it was last resumed and how much time was banked before that, and works out the elapsed time from a `java.time.Clock` on demand. Counting ticks would drift whenever the UI thread stalls. Passing the clock in lets the tests move time forward without sleeping. The cost is that sleep has to be detected: if two ticks arrive more than 60 seconds apart, the app asks whether to count the gap.

### Save locally, then sync

A finished session is appended to `sessions.tsv` before anything touches the network, and `synced.txt` records which ones reached the sheet. `Syncer` retries every 60 seconds, so going offline just means "N waiting to sync". The running session is checkpointed to `active.properties` every 30 seconds, and after a crash the app offers to recover it, ending at the last checkpoint. You can lose up to 30 seconds that way.

### No duplicate rows

Each session gets a UUID when it starts, and `GoogleSheetsLog` reads the ids already in the sheet before appending. If Google stores a row but the reply is lost, the retry sees the id and skips it. The id also survives crash recovery, so a session saved just before a crash isn't recovered a second time.

### One interface

`SessionLog` has one method, `log(Session)`, implemented by `GoogleSheetsLog` and by an in-memory fake in the tests. That is the only interface in the project. Everything else is a concrete class, because nothing else has two implementations.

### Task names are data, not formulas

Rows are sent with `valueInputOption=RAW`, so a task called `=SUM(A1)` is stored as text. Only the Summary formulas, which the app writes itself, use `USER_ENTERED`. Names are matched ignoring case and spaces, and the first spelling you used is kept.

### Sign-in uses a loopback redirect

`GoogleSignIn` runs the OAuth flow with PKCE, listens on `127.0.0.1` on a random free port using the JDK's built-in HTTP server, and checks the `state` value on the way back. That avoids bundling a web server. It also shows the sign-in link in a dialog with a copy button, for when no browser opens.

### The sheet does the maths

Dates and durations go to the sheet as numbers, and the sheet's own formats show them as `Tue 15 Dec 2026` and `1:02:05`. The Summary tab is one `QUERY` formula plus a couple of `MAP` formulas for this week and this month, so the totals update whenever the Log changes.

Three things here only showed up against the real Google API, because the test server accepts anything:

- Google's append skips a hidden first column and writes the row one column to the right. The session id is therefore the last column, and that is the one hidden.
- Appending with `INSERT_ROWS` copies the header's formatting onto each new row and shifts the Summary formulas' references down. The app appends with `OVERWRITE` into the empty, pre-formatted rows instead.
- `QUERY` refuses to add up a column formatted as a time of day, so "Time spent" is a number format that displays as `[h]:mm:ss`.

### The clock doesn't jiggle

JavaFX can't switch on a font's tabular figures, and no thin monospaced font exists on every platform. `ClockDigits` puts each digit in its own cell, as wide as the widest digit in the font, so the time never shifts sideways as it ticks.

### One animation

The only animated moment is the timer finishing: a short pop of the digits, two rings and a caption, with a chime made in code via `javax.sound.sampled`. The session is saved before the animation starts, and any key or click ends it at once. Buttons respond on press with an instant scale and no transition.

## Known limits

- In WSL, sound needs ALSA routed to WSLg's PulseAudio (`libasound2-plugins` and an `~/.asoundrc`), or the chime is silent. Rendering is software-only unless Mesa's D3D12 driver is used; `./gradlew run` sets that up when it detects WSL. The sign-in listener binds IPv4 because WSL only forwards IPv4 to Windows.
- Sleep detection is a guess. A frozen app looks the same as a sleeping laptop.
- The first spelling of a task name is remembered on this computer only.
- Reduce motion is a config file setting, because JavaFX 21 can't read the operating system's setting.
