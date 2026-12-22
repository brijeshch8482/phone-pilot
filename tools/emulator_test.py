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

tool("press_key", key="back")
_, error = tool("scroll", direction="down")
check(not error, "scroll works")

debug("stop")
time.sleep(1)
_, error = tool("get_screen")
check(error, "Stop blocks further actions")
adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")

debug("install")
time.sleep(4)
shot("6-installing")
state = wait_for(lambda: (lambda d: d if not d.get("install", "Working").startswith("Working") else None)(debug()), 420)

def note(title, text):
    print(title, text, flush=True)
    print("::warning::%s %%0A%s" % (title, text[-3500:].replace("%", "%25").replace("\n", "%0A")), flush=True)
def ex(cmd):
    debug("exec", cmd)
    time.sleep(2)
    return wait_for(lambda: adb("shell", "run-as", PKG, "cat", "files/exec.txt 2>/dev/null"), 45) or "none"

note("state", str(state))

import base64
N = adb("shell", "pm path %s" % PKG).replace("package:", "").splitlines()[0].rsplit("/", 1)[0] + "/lib/x86_64"
PRE = """cd linux; R=$PWD/rootfs; N=%s
LD="$R/usr/lib/x86_64-linux-gnu/ld-linux-x86-64.so.2 --library-path $R/usr/lib/x86_64-linux-gnu"
export PROOT_LOADER=$N/libproot-loader.so PROOT_TMP_DIR=$PWD/tmp HOME=/root PATH=/usr/bin:/system/bin
""" % N
def probe(title, script):
    adb("shell", "run-as", PKG, "rm", "-f", "files/exec.txt")
    debug("exec", base64.b64encode((PRE + script).encode()).decode())
    note(title, wait_for(lambda: adb("shell", "run-as", PKG, "cat", "files/exec.txt"), 45) or "none")
probe("files", "ls -la $R $R/lib64/ $N 2>&1 | head -40")
probe("direct-echo", "$LD $R/usr/bin/echo direct-ok; echo rc $?")
probe("direct-bash", "$LD $R/usr/bin/bash -c 'echo bash-ok'; echo rc $?")
probe("direct-claude", "$LD $R/usr/local/bin/claude.new --version 2>&1 | tail -5; echo rc $?")
probe("diag", "$LD --list-diagnostics | grep -E 'x86.*(preferred|isa|xsave)' | head -30")
probe("proot-trace", "PROOT_VERBOSE=9 $N/libproot.so -r rootfs -0 -w /root /usr/bin/echo hi 2>&1 | tail -22 | cut -c1-230")
probe("proot-noseccomp", "PROOT_NO_SECCOMP=1 $N/libproot.so -r rootfs -0 -w /root /usr/bin/echo hi 2>&1 | tail -3")
note("dmesg", adb("shell", "dmesg | grep -iE 'traps|invalid opcode' | tail"))
sys.exit(0)
