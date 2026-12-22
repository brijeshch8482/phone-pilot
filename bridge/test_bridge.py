"""End-to-end test: the real bridge and app server, a simulated phone, and a scripted Claude.

Build first with `gradle -PcoreOnly :core:testClasses`, then pass the test classpath in FAKE_PHONE_CP.
"""
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = "18765"

FAKE_CLAUDE = r'''#!/usr/bin/env python3
import json, os, sys, time, urllib.request
a = sys.argv
assert a[a.index("--tools") + 1] == "" and "--strict-mcp-config" in a
assert "ANTHROPIC_API_KEY" not in os.environ
server = json.load(open(a[a.index("--mcp-config") + 1]))["mcpServers"]["phone"]
def rpc(method, params, n=[0]):
    n[0] += 1
    r = urllib.request.Request(server["url"], json.dumps({"jsonrpc": "2.0", "id": n[0], "method": method, "params": params}).encode(), server["headers"])
    return json.load(urllib.request.build_opener(urllib.request.ProxyHandler({})).open(r))["result"]
def tool(name, **args): return rpc("tools/call", {"name": name, "arguments": args})
def out(**m): print(json.dumps(m), flush=True)
task = sys.stdin.read()
rpc("initialize", {"protocolVersion": "2025-06-18"})
assert len(rpc("tools/list", {})["tools"]) >= 10
if task == "crash": sys.exit("boom")
if task == "slow": time.sleep(60)
tool("open_app", app="YouTube")
tool("type_text", ref=1, text=task)
r = tool("press_key", key="enter")
out(type="assistant", message={"content": [{"type": "text", "text": "Searching"}]})
out(type="assistant", message={"content": [{"type": "text", "text": "Final"}]})
out(type="result", subtype="success", is_error=False, result="Final " + str("Results for " + task in r["content"][0]["text"]))
'''


class BridgeTest(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        bin_dir = os.path.join(self.home.name, "bin")
        os.mkdir(bin_dir)
        with open(os.path.join(bin_dir, "claude"), "w") as f:
            f.write(FAKE_CLAUDE)
        os.chmod(f.name, 0o755)
        self.env = dict(os.environ, HOME=self.home.name, PATH=bin_dir + ":" + os.environ["PATH"],
                        PHONE_PILOT_URL="http://127.0.0.1:" + PORT, ANTHROPIC_API_KEY="must-not-be-used")
        self.phone = subprocess.Popen(
            ["java", "-Dport=" + PORT, "-cp", os.environ["FAKE_PHONE_CP"], "dev.phonepilot.core.FakePhoneServerKt"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8")
        self.lines = []
        threading.Thread(target=lambda: self.lines.extend(iter(self.phone.stdout.readline, "")), daemon=True).start()
        self.expect("READY")

    def tearDown(self):
        for p in (getattr(self, "bridge", None), self.phone):
            if p:
                p.kill()
                p.wait()
        self.home.cleanup()

    def expect(self, text, seconds=15):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if any(text in line for line in list(self.lines)):
                return
            time.sleep(0.05)
        self.fail("%r not seen in %r" % (text, self.lines))

    def bridge_cmd(self, *args):
        return [sys.executable, os.path.join(HERE, "bridge.py"), *args]

    def start(self):
        subprocess.run(self.bridge_cmd("pair", "test-token"), env=self.env, check=True, capture_output=True)
        self.bridge = subprocess.Popen(self.bridge_cmd(), env=self.env, stdout=subprocess.DEVNULL)

    def send(self, text):
        self.phone.stdin.write(text + "\n")
        self.phone.stdin.flush()

    def test_wrong_code_is_rejected(self):
        r = subprocess.run(self.bridge_cmd("pair", "nope"), env=self.env, capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("rejected", r.stderr)

    def test_task_runs_and_reports(self):
        self.start()
        self.send("अरिजीत songs")
        self.expect("RESULT|Final True")
        self.assertEqual(sum("MESSAGE|" in x for x in self.lines), 1)
        mode = os.stat(os.path.join(self.home.name, ".phone-pilot", "config.json")).st_mode & 0o777
        self.assertEqual(mode, 0o600)

    def test_crash_is_reported_and_next_task_works(self):
        self.start()
        self.send("crash")
        self.expect("ERROR|boom")
        self.send("songs")
        self.expect("RESULT|Final True")

    def test_stop_kills_claude(self):
        self.start()
        self.send("slow")
        time.sleep(2)
        self.send("!stop")
        self.expect("Stopped by you")
        time.sleep(0.3)
        self.send("songs")
        self.expect("RESULT|Final True", 10)


if __name__ == "__main__":
    unittest.main()
