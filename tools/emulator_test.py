"""Drives a debug build on an emulator: the phone tools, then the built-in Claude Code.

Needs adb, a running emulator and app-debug.apk already installed.
"""
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

PKG = "dev.phonepilot.app"
PORT = 18765
SHOTS = os.environ.get("SHOTS", "screenshots")


def adb(*args, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=60)
    return r.stdout if binary else r.stdout.decode(errors="replace").strip()


def shot(name):
    os.makedirs(SHOTS, exist_ok=True)
    with open(os.path.join(SHOTS, name + ".png"), "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))


def http(method, path, body=None, timeout=90):
    r = urllib.request.Request("http://127.0.0.1:%d%s" % (PORT, path), None if body is None else json.dumps(body).encode(), method=method)
    r.add_header("Authorization", "Bearer " + TOKEN)
    with urllib.request.urlopen(r, timeout=timeout) as response:
        raw = response.read()
        return json.loads(raw) if raw else None


def tool(name, **args):
    result = http("POST", "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}})["result"]
    text = result["content"][0]["text"]
    print("--- %s %s error=%s\n%s" % (name, args, result["isError"], text[:1500]), flush=True)
    return text, result["isError"]


def check(condition, message):
    if not condition:
        shot("failure")
        log = adb("logcat", "-d", "-t", "60", "AndroidRuntime:E", "*:S")
        print(log)
        print("::error::%s %s" % (message, log[-800:].replace("\n", "%0A")))
        sys.exit(1)
    print("PASS " + message, flush=True)


def ref(screen, pattern):
    m = re.search(r"^\[(\d+)\] (?=.*%s)" % pattern, screen, re.M | re.I)
    check(m, "found element matching %s" % pattern)
    return int(m.group(1))


def debug(do="", value=""):
    out = adb("shell", "am broadcast -a %s.DEBUG_TASK -n %s/.DebugTaskReceiver --es do '%s' --es value '%s'" % (PKG, PKG, do, value))
    m = re.search(r'data="(.*)"\s*$', out, re.S)
    if not m:
        return {}
    return json.loads(m.group(1))


def wait_for(probe, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        try:
            value = probe()
            if value:
                return value
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(1)
    return None


adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
time.sleep(3)
shot("1-home-off")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", PKG + "/" + PKG + ".PilotService")
adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
adb("forward", "tcp:%d" % PORT, "tcp:8765")


def read_token():
    prefs = adb("shell", "run-as", PKG, "cat", "shared_prefs/settings.xml")
    m = re.search(r'name="token">([^<]+)<', prefs)
    return m and m.group(1)


# The service makes a new token each time it starts.
TOKEN = "none"


def server_up():
    try:
        http("GET", "/mcp")
    except urllib.error.HTTPError as e:
        return e.code == 401


check(wait_for(server_up), "service starts and rejects a wrong token")
TOKEN = wait_for(read_token) or ""
check(TOKEN, "token is stored")

_, error = tool("get_screen")
check(error, "tools refuse to run without a task")

shot("2-home-on")
check(debug("hold", "test").get("task") == "RUNNING", "a task starts")

apps, _ = tool("list_apps")
check("Clock" in apps and "com.android.settings" not in apps, "apps are listed without blocked ones")
_, error = tool("open_app", app="com.android.settings")
check(error, "Settings can't be opened")
screen, error = tool("press_key", key="home")
check(not error, "home works")

check("Phone Pilot pointer" in adb("shell", "dumpsys", "window", "windows"), "the pointer is shown during a task")
screen, error = tool("open_app", app="Clock")
check(not error and "Alarm" in screen, "Clock opens and its screen is read")
shot("3-task-running")
screen, error = tool("tap", ref=ref(screen, r'"Alarm'))
check(not error, "a plain tap works")

answer = {}
for _ in range(5):  # The emulator can be slow to draw the tab.
    if "Add alarm" in screen:
        break
    screen, error = tool("wait", seconds=2)
add = ref(screen, r'"Add alarm')
debug("confirm", "on")
call = threading.Thread(target=lambda: answer.update(zip(("text", "error"), tool("tap", ref=add))))
call.start()
time.sleep(3)
check(call.is_alive(), "a risky tap waits for approval")
shot("4-approval")
width, height = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
density = int(re.search(r"(\d+)", adb("shell", "wm", "density")).group(1)) / 160
y = 130
while call.is_alive() and y < 400:
    adb("shell", "input", "tap", str(int(width - 65 * density)), str(int(y * density)))
    y += 12
    time.sleep(0.4)
call.join(70)
check(answer.get("error") is False, "tapping Allow runs the action")
shot("5-after-approval")
debug("confirm", "off")

tool("press_key", key="back")
_, error = tool("scroll", direction="down")
check(not error, "scroll works")

# An app with a button that it has protected from services like this one.
screen, error = tool("open_app", app="Test Shop")
check(not error and "Show details" in screen and "Does nothing" in screen, "the test shop opens")
check("Reserve" not in screen, "a protected button can't be seen")
shot("5-protected-button")
top, bottom = (re.search(r'"%s"[^\n]*@(\d+),(\d+)' % name, screen) for name in ("Show details", "Does nothing"))
result, error = tool("tap", ref=ref(screen, r'"Show details'))
check(not error and result.startswith("Done:") and "Details shown: 1" in result, "a tap that works is reported as done")
result, error = tool("tap", ref=ref(result, r'"Does nothing'))
check(not error and "no change" in result and "Done:" not in result, "a tap without effect is not reported as done")
x, step = int(top[1]), (int(bottom[2]) - int(top[2])) // 2
y = int(bottom[2]) + step
result, error = tool("draw", paths=["M%d %d h300 M%d %d a100 100 0 1 1 0 1" % (x - 150, y - 60, x - 100, y)])
m = re.search(r"lines: (\d+), drawn: (\d+)", result)
check(not error and m and m[1] == "2" and 800 < int(m[2]) < 1000, "two lines are drawn: %s" % (m and m[0]))
result, error = tool("swipe", x1=x - 200, y1=y, x2=x + 200, y2=y, hold=True)
m = re.search(r"lines: (\d+), drawn: (\d+)", result)
check(not error and m and m[1] == "3", "a drag after a long press is one line: %s" % (m and m[0]))
answer = {}
call = threading.Thread(target=lambda: answer.update(zip(("text", "error"), tool("tap", x=int(top[1]), y=(int(top[2]) + int(bottom[2])) // 2))))
call.start()
time.sleep(3)
check(call.is_alive(), "a tap where the protected button is waits for approval")
debug("stop")
call.join(30)
check(answer.get("error"), "without approval that tap is not made")
debug("hold", "test")
screen, _ = tool("get_screen")
check("reserved: 0" in screen, "the protected button was not pressed")

debug("stop")
time.sleep(1)
_, error = tool("get_screen")
check(error, "Stop blocks further actions")
adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")

adb("shell", "pm", "grant", PKG, "android.permission.RECORD_AUDIO")
debug("voice", "on")
check(wait_for(lambda: debug().get("voice")), "voice mode starts")
adb("shell", "input", "keyevent", "KEYCODE_HOME")
time.sleep(3)
shot("6-voice-mode")
windows = adb("shell", "dumpsys", "window", "windows")
check("Phone Pilot voice" in windows, "the floating button is shown over the home screen")
services = adb("shell", "dumpsys", "activity", "services", PKG)
check(re.search(r"VoiceService[\s\S]*?isForeground=true", services), "the microphone service runs in the foreground")
debug("hold", "test")
time.sleep(1)
screen, error = tool("scroll", direction="up")
check(not error, "gestures work with the floating button on the screen")
# In voice mode a question is only spoken, unless this device has no speech recognition.
hears = "RecognitionService" in adb("shell", "cmd", "package", "query-services", "-a", "android.speech.RecognitionService")
question = threading.Thread(target=lambda: tool("ask_user", question="Which Rahul?"))
question.start()
time.sleep(4)
check(question.is_alive(), "a question waits for its answer in voice mode")
card = "Phone Pilot question" in adb("shell", "dumpsys", "window", "windows")
check(card != hears, "the question is %s" % ("asked by voice, without a dialog" if hears else "shown, as there is no speech recognition"))
shot("6-question")
debug("stop")
question.join(30)
debug("hold", "test")
debug("enqueue", "second")
state = debug("enqueue", "third") or debug()
check(state.get("queue") == 2 and state.get("prompt") == "test", "tasks wait while another one runs")
debug("next")
state = debug()
check(state.get("queue") == 1 and state.get("prompt") == "second" and state.get("task") == "RUNNING", "the next task on the list starts")
time.sleep(3)
shot("6-to-do")
debug("voice", "off")
time.sleep(2)
check(debug().get("task") == "STOPPED", "turning voice mode off stops the task")
check("Phone Pilot voice" not in adb("shell", "dumpsys", "window", "windows"), "the floating button is gone")
adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")

debug("install")
time.sleep(4)
shot("6-installing")
state = wait_for(lambda: (lambda d: d if not d.get("install", "Working").startswith("Working") else None)(debug()), 420)
check(state and state["install"] == "Ready", "Claude Code installs and runs inside the app: %s" % (state or debug()))
time.sleep(1)
shot("7-sign-in-choice")

debug("login")
state = wait_for(lambda: (lambda d: d if d.get("link") else None)(debug()), 90)
time.sleep(1)
shot("8-login-terminal")
check(state and "oauth" in state["link"], "the login terminal shows the sign-in link: %s" % (state or debug()))
debug("close-login")

debug("install", "codex")
time.sleep(3)
state = wait_for(lambda: (lambda d: d if not d.get("install", "Working").startswith("Working") else None)(debug()), 420)
check(state and state["install"] == "Ready" and "CODEX" in state["installed"], "Codex installs and runs inside the app: %s" % (state or debug()))
debug("login", "codex")
state = wait_for(lambda: (lambda d: d if "openai" in (d.get("link") or "") else None)(debug()), 60)
time.sleep(1)
shot("10-login-chatgpt")
check(state and "oauth" in state["link"], "the ChatGPT sign-in link is shown: %s" % (state or debug()))
debug("close-login")
debug("fake-chatgpt")
debug("submit", "Say hello")
state = wait_for(lambda: (lambda d: d if d.get("task") in ("DONE", "FAILED") else None)(debug()), 150)
check(state and state["task"] == "FAILED" and "ChatGPT is signed out" in state["last"],
      "Codex starts, reaches OpenAI and says that nobody is signed in: %s" % (state or debug()))

debug("key", "sk-ant-api03-not-a-real-key")
debug("submit", "Say hello")
state = wait_for(lambda: (lambda d: d if d.get("task") in ("DONE", "FAILED") else None)(debug()), 150)
time.sleep(1)
shot("9-dummy-key")
check(state and state["task"] == "FAILED" and re.search("api.key|authenticat|401", state["last"], re.I),
      "Claude Code starts, reaches Anthropic and has the dummy key refused: %s" % (state or debug()))
check(PKG not in adb("logcat", "-d", "AndroidRuntime:E", "*:S"), "the app did not crash")
