# Phone Pilot

An Android app that does tasks on your phone when you type or speak them, in Hindi or English. For example: *"YouTube खोलो और अरिजीत के गाने सर्च करो"*.

It runs on the phone alone, with no computer and no API key. Claude Code runs in Termux with your own Claude subscription.

```
Phone Pilot app  <-- 127.0.0.1 -->  bridge.py + Claude Code (Termux)  <-->  Claude
 reads the screen, taps, asks you     decides the next step
```

This is an early version for personal testing.

## Setup

You need Android 11 or later, about 3 GB of free space, and Wi-Fi.

1. **Install the app.** On the phone, download `phone-pilot.apk` from [Releases](../../releases) and open it.
2. **Turn on phone control.** In the app, tap **Turn on** and enable Phone Pilot under Accessibility. If Android says the setting is restricted, open Settings > Apps > Phone Pilot, tap the menu at the top right, choose **Allow restricted settings**, and try again.
3. **Install Termux** from [F-Droid](https://f-droid.org/packages/com.termux/), not the Play Store. Open it and run:
   ```
   curl -fsSL https://raw.githubusercontent.com/brijeshch8482/phone-pilot/main/bridge/setup.sh | bash
   ```
4. **Sign in.** Run `phone-pilot login`, sign in with your Claude account, then type `/exit`.
5. **Pair.** In the app, tap **Copy pairing code**. In Termux run `phone-pilot pair`, paste the code and press Enter.
6. **Start.** Run `phone-pilot` and leave Termux open. The app shows "Claude is connected".

Set the battery setting to **Unrestricted** for both Termux and Phone Pilot. Otherwise Android may close them.

For quicker replies, start with `phone-pilot --model haiku` or `--model sonnet`.

### First tests

1. `Open Clock and tell me which alarms are set`
2. `YouTube खोलो और अरिजीत सिंह के गाने सर्च करो`
3. `WhatsApp पर <name> को लिखो कि मैं लेट आऊँगा`. It must ask before sending. Try **Don't allow** first.

## Safety

These rules are enforced by the app, so text on a screen can't switch them off.

- Phone tools work only while a task you gave is running. A **Stop** button stays on screen.
- It asks before tapping things like send, delete, buy, call or install, and before tapping unnamed buttons. No answer in 60 seconds means no.
- Known banking, payment, password-manager and settings apps, the Play Store and Termux are blocked. Add others under Settings.
- Password fields, card numbers and one-time codes are removed before screen text is sent.
- Claude gets the phone tools only: no shell, files or web access.
- The local server listens on this phone only and needs the pairing code.

Limits to know about:

- Risky buttons and private data are found by matching words and patterns, so some can be missed. Watch it work, and add any bank app that isn't blocked.
- Text on your screen during a task is sent to Claude.
- Each task counts against your Claude plan.
- Signing in with your subscription is for your own use. To give the app to others, switch to the Claude API.

## Problems

| What you see | What to do |
|---|---|
| `CANNOT LINK EXECUTABLE` in Termux | Run `pkg upgrade -y`, then the setup command again |
| "Claude is not connected" | Open Termux and run `phone-pilot` |
| "The app rejected this code" | Copy the pairing code again and run `phone-pilot pair` |
| `Not logged in` or `Invalid API key` | Run `phone-pilot login` |
| Termux closes by itself | Set its battery setting to Unrestricted |
| Phone control turns itself off | Do the same for Phone Pilot, and lock it in the recent apps list |
| An app's screen can't be read | Allow screenshots in Phone Pilot's settings |

To remove everything, uninstall Phone Pilot and Termux.

## Code

| Folder | What it is |
|---|---|
| `core/` | Safety rules, phone tools, task state and the local server. Plain Kotlin with unit tests |
| `app/` | The Android app: accessibility service, overlay and screens |
| `bridge/` | Termux setup script and the script that runs Claude Code |
| `tools/` | Emulator test |

```
./gradlew :core:test :app:assembleDebug
./gradlew -PcoreOnly :core:test    # without the Android SDK
FAKE_PHONE_CP=$(./gradlew -q :core:printTestClasspath | tail -1) python3 bridge/test_bridge.py
```

To publish an APK, open Actions > Build > **Run workflow** on `main`, or push a tag such as `v0.1.1`. All tests run first.
