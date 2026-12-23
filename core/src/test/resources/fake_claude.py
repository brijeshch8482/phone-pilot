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
rpc("initialize", {"protocolVersion": "2025-06-18"})
assert len(rpc("tools/list", {})["tools"]) >= 11
for turn, line in enumerate(sys.stdin, 1):
    text = json.loads(line)["message"]["content"]
    task = text.splitlines()[-1].split(": ", 1)[1]
    if task == "crash": sys.exit("boom")
    if task == "slow": time.sleep(60)
    if task == "chatter":
        out(type="result", subtype="success", is_error=False, result="[IGNORE]")
        continue
    tool("open_app", app="YouTube")
    r = tool("type_text", ref=1, text=task, submit=True)
    out(type="assistant", message={"content": [{"type": "text", "text": "Searching"}]})
    out(type="assistant", message={"content": [{"type": "text", "text": "Final"}]})
    ok = "Results for " + task in r["content"][0]["text"]
    out(type="result", subtype="success", is_error=False, result=f"Final {ok}, turn {turn}, earlier {'Earlier' in text}")
    if task == "leave": sys.exit(0)
