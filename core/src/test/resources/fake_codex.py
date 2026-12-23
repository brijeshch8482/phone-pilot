#!/usr/bin/env python3
import json, os, sys, tomllib, urllib.request
a = sys.argv
folder = a[a.index("-C") + 1]
assert a[1] == "exec" and "shell_tool" in a and a[-1] == "-"
conf = tomllib.load(open(folder + "/config.toml", "rb"))
assert open(conf["model_instructions_file"]).read().startswith("You operate")
server = conf["mcp_servers"]["phone"]
def tool(name, **args):
    r = urllib.request.Request(server["url"], json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}).encode(),
        {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ[server["bearer_token_env_var"]]})
    return json.load(urllib.request.build_opener(urllib.request.ProxyHandler({})).open(r))["result"]["content"][0]["text"]
def out(**m): print(json.dumps(m), flush=True)
task = sys.stdin.read().split(": ", 1)[1]
out(type="thread.started", thread_id="x")
if task == "nobody": sys.exit("Error: Not logged in. Run `codex login`")
if task == "denied":
    out(type="error", message="Reconnecting... 1/5")
    out(type="turn.failed", error={"message": "unexpected status 401 Unauthorized"})
    sys.exit(1)
r = tool("search", where="youtube", query=task)
out(type="item.completed", item={"type": "agent_message", "text": "Final " + str("Results for " + task in r)})
out(type="turn.completed", usage={})
