# Phone Pilot

Phone Pilot is an Android app that operates your phone for you. Type or speak a task in Hindi or English, such as "Open YouTube and search for Arijit Singh songs", and it opens apps, taps, types and scrolls until the task is done.

It runs entirely on the phone, without a computer. The reasoning is done by Claude or ChatGPT through your own subscription; a Claude API key also works.

> **Status:** version 0.6.5, an early personal project. It is free for noncommercial use and is not intended for the Play Store.
>
> Phone Pilot is an independent project. It is not affiliated with or endorsed by Anthropic or OpenAI.

| Setup | Tasks and to-do list | Settings |
|---|---|---|
| <img src="docs/images/setup.png" width="240" alt="Setup guide with sign-in options for Claude and ChatGPT"> | <img src="docs/images/todo.png" width="240" alt="Home screen with a running task and a list of tasks to do next"> | <img src="docs/images/settings.png" width="240" alt="Settings with the choice of Claude or ChatGPT and a model"> |

## Contents

- [Features](#features)
- [Installation](#installation)
- [Usage](#usage)
- [Safety and privacy](#safety-and-privacy)
- [Known limitations](#known-limitations)
- [Troubleshooting](#troubleshooting)
- [Architecture](#architecture)
- [Development](#development)
- [License](#license)

## Features

- **Typed and spoken tasks** in Hindi and English. The app replies in the language of each command.
- **Voice mode** with a floating button that stays on top of other apps and listens all the time, also while it works or speaks.
- **To-do list.** Tasks given during another task are remembered and done one after another.
- **Interruptible speech.** The app stops talking when you start.
- **Speech filtering.** The app works out whether speech is meant for it and ignores other conversation.
- **Spoken approval.** Before it sends, buys, deletes or calls, it asks aloud and accepts a spoken yes or no.
- **Swiping and drawing.** It can slide, drag and draw, for games, maps, drawings and notes.
- **On-screen pointer** that shows where it is tapping and what it is doing.
- **Claude or ChatGPT**, with a choice of models. Both can be signed in, and you can switch between them in Settings.
- **Blocked apps.** Known banking, payment, password-manager and settings apps can't be opened or read.
- **Guided setup** that explains each Android setting it needs.

## Installation

### Requirements

- A 64-bit phone with Android 11 or later
- About 1 GB of free storage and a Wi-Fi connection
- A paid Claude or ChatGPT subscription, or a Claude API key

### Steps

1. **Install the app.** On the phone, open the [`apk-download` branch](../../tree/apk-download), select the APK and download it. Android may warn that the app was built for an older version of Android. This is expected; see [Architecture](#architecture).
2. **Turn on phone control.** In step 1 of the setup guide, open Accessibility settings, choose Phone Pilot, turn on **Use Phone Pilot** and tap **Allow**. The guide also explains what to do if Android shows "Restricted setting".
3. **Allow background use.** In step 2, tap **Allow** so that Android does not close the app during a task.
4. **Install Claude or ChatGPT.** In step 3, choose the service you subscribe to. Keep the app open while it downloads about 200 MB.
5. **Sign in.** Tap the sign-in button, then **Open sign-in page**. If Claude's page shows a code, copy it and tap **Paste code**. The sign-in window closes by itself when it is finished.

To update, install the new APK over the old one. Your sign-in and settings are kept.

## Usage

### Example tasks

| Task | What to expect |
|---|---|
| "Open Clock and tell me which alarms are set" | Reads the screen and answers |
| "Open YouTube and search for Arijit Singh songs" | Opens the search results directly |
| "Tell Rahul on WhatsApp that I will be late" | Writes the message, then asks before sending it |

### Voice mode

Tap **Start voice mode**. The app moves to the background and a floating button appears. Speak a command, and speak the next one whenever you like. The app remembers the conversation, so follow-ups such as "play the first one" work. A completed action is confirmed with a short "Done, OK", or its Hindi equivalent.

| Button color | State | Tap to |
|---|---|---|
| Green | Listening | Pause |
| Red | Working | Stop the task |
| Blue | Speaking | Skip the speech |
| Grey | Paused or waiting | Listen |

The button can be dragged anywhere. The cross ends voice mode, stops the task and closes the app.

**Approvals.** The app reads out what it is about to do, including the message and the recipient when it can identify them. In voice mode it asks only by voice, with no dialog on the screen, and "yes" or "send it" is enough. If your answer is unclear it asks again. No answer within 90 seconds counts as no. For typed tasks, or while the microphone is paused, the question appears on the screen.

**To-do list.** The phone has one screen, so tasks run one at a time. While one is running, an orchestrator agent listens and decides what to do with what you say:

| You say | What happens |
|---|---|
| "Then set an alarm for six" | The task goes on the to-do list and runs next |
| "No, write that I'll come tomorrow" | The running task is changed and started again |
| "Leave out the songs" | That task is taken off the list |
| "What are you doing?" | It answers, and the work goes on |
| "Stop" | The running task ends and the list is cleared |

The list is also shown in the app, where tasks can be added by typing and removed.

**Interrupting.** Start talking and the app goes quiet and listens. It recognizes its own voice by the words it is saying.

**Continuous listening.** Voice mode listens until you pause it or turn it off. It waits only during calls and while the screen is off, and resumes by itself afterwards. Speech is recognized by the phone's own speech service. From Android 13 the app asks it for one long session, and from Android 14 it also asks it to tell Hindi from English. Not every speech service supports this; without it the service ends its turn at every short pause and starts again, and the app joins those parts into one sentence.

**Music and video.** Commands work while sound is playing. If the app has taken song lyrics for commands three times, it asks you to start with its name for the next two minutes, for example "Pilot, stop the music".

### Settings

| Setting | Purpose |
|---|---|
| Claude or ChatGPT | Choose the service, switch accounts, sign out or, for Claude, use an API key |
| Model | **Fast** is the default and suits phone tasks. Larger models are slower and use more of your plan |
| Ask before every tap and text | Adds a confirmation to every tap and text entry in typed tasks |
| Allow screenshots | Needed for games and drawings, and for apps whose screens can't be read as text |
| Only when I say "Pilot" | Accepts only spoken commands that start with the name |
| Stop talking when I speak | Turn it off if the app interrupts itself |
| Listen while music plays | Turn it off if listening interrupts your music |
| Voice language | The Hindi option also understands English |
| Blocked apps | Shows the blocked apps on your phone and lets you add more |

## Safety and privacy

The app itself enforces these rules, so neither the model nor text on a screen can switch them off.

- **Active tasks only.** The phone can be controlled only while a task you gave is running, and you can stop it at any time.
- **Swipes and drawings** can't be used as a hidden tap, and a slider such as "slide to pay" needs your approval. In a game whose buttons can't be read, it asks once per task before it taps.
- **Approval for risky actions.** Sending, deleting, buying, calling, installing and similar actions need your approval, as do buttons without a name. The app writes the question from what is on the screen; the model does not.
- **Blocked apps and pages.** Known banking, payment, password-manager, settings and terminal apps and the Play Store are blocked. Bank and payment pages are blocked in common browsers while the address bar is visible.
- **Redaction.** Password fields, card numbers and one-time codes are removed before screen text is sent.
- **Limited tools.** The worker agent receives the phone tools only, with no shell, file or web access. The orchestrator has no tools at all.
- **Local server.** The server that provides the tools accepts connections from this phone only and requires a secret that changes each time it starts.
- **Credentials.** An API key is stored encrypted. Subscription sign-ins are kept by Claude Code and Codex in the app's private storage.

### What leaves the phone

- During a task, the text on the screen is sent to the service you chose. Screenshots are sent only if you allow them, and private details can't be removed from them.
- In voice mode, the phone's speech service turns sound into text, usually over the internet. That text is sent to the service you chose so that it can tell whether it is a command. With **Only when I say "Pilot"** on, only commands that start with the name, and your answers to its questions, are sent.

## Known limitations

- Risky buttons and private data are recognized by words and patterns, so some can be missed. Watch the app while it works, and block any banking app it does not recognize.
- Every move takes a few seconds, so puzzles and other turn-based games are possible but fast games are not.
- Drawings are simple line drawings.
- From Android 14, an app can protect a button so that only accessibility tools can use it. Phone Pilot is not one and does not claim to be, so it can't see such a button. It stops and says "The “Reserve” button may be hidden from accessibility services by the app. Please press it yourself." Android does not say when a button is protected, so this is a guess.
- Anyone nearby can give a command, or answer a question, while the app is listening.
- Continuous listening uses more battery, and speech that turns out not to be a command still counts against your plan.
- Automated tests cover setup, phone control, approvals and voice mode with simulated speech. A complete task with a ChatGPT account and recognition of real speech have not been confirmed on a physical phone.
- Anthropic [does not permit](https://code.claude.com/docs/en/legal-and-compliance) third-party apps to offer Claude subscription sign-in to their users. If you did not build this app for yourself, use a Claude API key. Check the terms of the service you choose before you sign in.

## Troubleshooting

| Problem | Solution |
|---|---|
| The installation stops or reports a lost connection | Check Wi-Fi, turn off any VPN or ad blocker, and tap **Install** again. It continues where it stopped |
| "Claude Code does not run on this phone", or the same for Codex | Open an issue with the full message, phone model and Android version |
| "Claude is signed out" or "ChatGPT is signed out" | Sign in again from Settings |
| Phone control turns itself off | Set the app's battery use to Unrestricted and lock the app in the recent apps list |
| An app's screen can't be read | Turn on **Allow screenshots** in Settings |
| The button says to start with "Pilot" | Say "Pilot" and then the command, or turn off **Only when I say "Pilot"** in Settings |
| Voice mode reacts to other conversations | Turn on **Only when I say "Pilot"** |
| The app stops in the middle of its own sentence | Turn off **Stop talking when I speak** |
| Music keeps pausing in voice mode | Turn off **Listen while music plays** |

To remove everything, uninstall the app.

## Architecture

```mermaid
flowchart LR
    User["Typed or spoken task"] --> Session["Current task and to-do list"]
    Speech["Speech during a task"] --> Listener["Orchestrator agent<br>without phone tools"]
    Listener --> Session
    Session --> Agent["Worker agent: Claude Code or Codex<br>in a small Ubuntu system"]
    Agent <--> Cloud["Claude or ChatGPT"]
    Listener <--> Cloud
    Agent --> Server["Local tool server"]
    Server --> Policy["Safety rules and approval"]
    Policy --> Service["Accessibility service"]
    Service --> Phone["Apps on the phone"]
```

| Folder | Contents |
|---|---|
| `core/` | Safety rules, phone tools, local server, language detection and the code that runs Claude Code and Codex. Plain Kotlin, without Android |
| `app/` | The Android app: accessibility service, voice mode, overlays, installer, sign-in and screens |
| `terminal/` | The terminal view from Termux, used for sign-in |
| `tools/` | Native build script and emulator test |

- **Downloads.** The app downloads Ubuntu Base from ubuntu.com and Claude Code or Codex from npm, verifies their hashes and runs them with [proot](https://github.com/termux/proot).
- **Target version.** `targetSdk` is 28 because Android lets only apps that target Android 9 or older run downloaded programs.
- **Codex version.** Codex is pinned to one version, because the settings that limit it to the phone tools were verified with that version.

## Development

Building the app requires JDK 17 and the Android SDK.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# Core tests only, without the Android SDK
./gradlew -PcoreOnly :core:test
```

GitHub Actions runs the unit tests and lint on every push, builds the APKs and tests the app on an Android emulator.

To publish a release, open **Actions > Build > Run workflow** on `main`, or push a tag such as `v0.6.5`. All tests run first. Release builds are signed with a different key than the APK on the `apk-download` branch, so uninstall the app before switching between them.

## License

Phone Pilot is available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md). In short:

- **You may** use, study, change and share it for personal and other noncommercial purposes.
- **You may not** sell it, or use it or a modified version for any commercial purpose.
- **If you share it**, include the license and its copyright notice.

The license text is what counts; this summary does not replace it. Because commercial use is restricted, the project is source-available rather than open source as the Open Source Initiative defines it.

### Third-party components

These parts keep their own licenses, and the restriction above does not apply to them.

| Component | License |
|---|---|
| Termux terminal view, in `terminal/` | [Apache 2.0](licenses/Apache-2.0.txt) |
| proot | [GPL 2.0](licenses/GPL-2.0.txt) |
| talloc | [LGPL 3.0](licenses/LGPL-3.0.txt), which builds on [GPL 3.0](licenses/GPL-3.0.txt) |

The compiled proot, talloc and terminal helper libraries are in `app/src/main/jniLibs`. `tools/build-native.sh` builds them and names the exact sources.
