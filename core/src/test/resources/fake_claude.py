#!/usr/bin/env python3
import json, os, sys, time, urllib.request
a = sys.argv
assert a[a.index("--tools") + 1] == "" and "--strict-mcp-config" in a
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
