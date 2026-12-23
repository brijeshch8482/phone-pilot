# Phone Pilot

An Android app that does tasks on your phone when you type or speak them, in Hindi or English. For example: *"YouTube खोलो और अरिजीत के गाने सर्च करो"*.

It runs on the phone alone, with no computer. Claude Code or Codex runs inside the app, with your own Claude subscription, ChatGPT subscription or Claude API key.

This is a personal project and an early version. It is not meant for the Play Store.

## Setup

You need a 64-bit phone with Android 11 or later, 1 GB of free space and Wi-Fi.

1. **Install the app.** Download the APK from [Releases](../../releases) on the phone and open it. Android may warn that it was made for an older version of Android; that is expected (see [Code](#code)).
2. **Turn on phone control.** Follow step 1 in the app: open Accessibility settings, choose Phone Pilot, turn on **Use Phone Pilot** and tap **Allow**. Step 1 also shows what to do if Android says "Restricted setting".
3. **Let it run in the background.** Tap **Allow** in step 2. Otherwise Android may close it during a task.
4. **Install Claude or ChatGPT.** Tap the one you have a subscription for and keep the app open. It downloads about 200 MB.
5. **Sign in.** Tap **Sign in with Claude subscription** or **Sign in with ChatGPT subscription**. A terminal opens: tap **Open sign-in page** and sign in. If Claude's page shows a code, copy it and tap **Paste code**. The terminal closes by itself. For Claude you can also choose **Use an API key**.

You can add the other one later in **Settings** and switch between them there.

### Voice mode

Tap **Start voice mode**. The app goes to the background and a floating button appears. Speak a command, wait for the spoken result, then speak the next one. It remembers what was said since voice mode started, so "play the first one" works.

- **Talking to someone else:** it works out whether you are talking to it, and stays silent if not. Turn on **Only when I say "Pilot"** in Settings if it reacts too often.
- **Permission:** it reads out what it is about to send and to whom, and asks. Say "हाँ, भेज दो" or "नहीं". If the answer isn't clear it asks again, and after three tries waits for a tap.
- **When done** it only says "हो गया, ओके", or "Done, OK" in English.
- **Language:** it asks and answers in the language of each command, Hindi or English.
- **Pointer:** a mouse pointer shows where it taps and what it is doing.

| Button | Meaning | Tap |
|---|---|---|
| Green | Listening | Pause |
| Red | Working | Stop the task |
| Blue | Saying the result | Skip it |
| Grey | Paused, microphone off | Listen |

Drag it anywhere. The cross ends voice mode, stops the task and closes the app. It keeps listening until you pause it or turn it off. It waits only while it works or speaks, during calls, and while the screen is off, and then goes on by itself.

While music or a video plays, start with the name: "Pilot, stop the music". Otherwise songs would become commands. If listening interrupts your music, turn off **Listen while music plays** in Settings.

To switch account, use an API key, pick a model or update Claude Code, open **Settings** in the app.

### First tests

1. `Open Clock and tell me which alarms are set`
2. `YouTube खोलो और अरिजीत सिंह के गाने सर्च करो`
3. `WhatsApp पर <name> को लिखो कि मैं लेट आऊँगा`. It must ask before sending. Try **Don't allow** first.

## Safety

These rules are enforced by the app, so text on a screen can't switch them off.

- Phone tools work only while a task you gave is running. A **Stop** button stays on screen.
- It asks before tapping things like send, delete, buy, call or install, and before tapping unnamed buttons, also in voice mode. Browsing, searching and other everyday taps don't ask. No answer in 90 seconds means no. The question is made by the app from what is on the screen, not by the model.
- Known banking, payment, password-manager and settings apps, the Play Store and terminal apps are blocked. Settings > **Blocked apps** lists the ones found on your phone, and you can add more there.
- Bank and payment pages are blocked in common browsers while the address bar is visible.
- Password fields, card numbers and one-time codes are removed before screen text is sent.
- Claude and ChatGPT get the phone tools only: no shell, files or web access.
- The local server listens on this phone only and needs a secret that changes each time it starts.
- An API key is stored encrypted. Subscription sign-ins are stored by Claude Code and Codex in the app's private folder.

Limits to know about:

- Risky buttons and private data are found by matching words and patterns, so some can be missed. Watch it work, and add any bank app that isn't blocked.
- Text on your screen during a task is sent to Claude or ChatGPT, whichever you chose. So is what the microphone hears in voice mode, as text, unless **Only when I say "Pilot"** is on.
- Voice mode uses the phone's speech service, which usually sends sound to its maker, such as Google. Anyone nearby can give a command, or answer a question with yes, while it listens.
- Each task counts against your Claude or ChatGPT plan, or is billed to your API key.
- Signing in with your subscription is for your own use. To give the app to others, switch to an API.

## Problems

| What you see | What to do |
|---|---|
| The install stops or says the internet dropped | Check Wi-Fi, turn off any VPN or ad blocker, and tap **Install** again. It continues where it stopped |
| "Claude Code does not run on this phone" | Copy the message into an issue, with your phone model and Android version |
| "Claude is signed out" or "ChatGPT is signed out" | Sign in again from Settings |
| Phone control turns itself off | Set the battery setting to Unrestricted, and lock the app in the recent apps list |
| An app's screen can't be read | Allow screenshots in Phone Pilot's settings |

To remove everything, uninstall the app.

## Code

| Folder | What it is |
|---|---|
| `core/` | Safety rules, phone tools, local server and the part that runs Claude Code and Codex. Plain Kotlin with unit tests |
| `app/` | The Android app: accessibility service, overlay, installer, sign-in and screens |
| `terminal/` | Terminal view from Termux (Apache 2.0) |
| `tools/` | Native build script and emulator test |

The app downloads Ubuntu Base from ubuntu.com and Claude Code or Codex from npm, checks their hashes, and runs them with [proot](https://github.com/termux/proot). Android lets only apps that target Android 9 or older run downloaded programs, so `targetSdk` is 28. Codex is pinned to one version, because the settings that keep it to the phone tools were checked with that version.

`app/src/main/jniLibs` holds the output of `tools/build-native.sh`: proot (GPL-2.0) with talloc (LGPL-3.0), and the terminal's helper library. The script names the exact sources.

```
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
./gradlew -PcoreOnly :core:test    # without the Android SDK
```

To publish an APK, open Actions > Build > **Run workflow** on `main`, or push a tag such as `v0.1.1`. All tests run first.
