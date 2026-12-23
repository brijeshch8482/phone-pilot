#!/usr/bin/env python3
"""Plays Claude Code or Codex as the orchestrator: answers with the orders written after "=> " in the message."""
import json, sys, time
a = sys.argv
def out(**m): print(json.dumps(m), flush=True)
if "exec" in a:
    assert "mcp_servers.phone.enabled=false" in a
    text = sys.stdin.read()
    out(type="item.completed", item={"type": "agent_message", "text": text.split("=> ")[-1].replace("; ", "\n")})
    out(type="turn.completed", usage={})
    sys.exit()
assert "--mcp-config" not in a and a[a.index("--tools") + 1] == "" and "--strict-mcp-config" in a
for line in sys.stdin:
    text = json.loads(line)["message"]["content"]
    order = text.split("=> ")[-1]
    if order == "crash": sys.exit(1)
    if order == "slow": time.sleep(30)
    if order == "echo": order = "SAY: " + text.split("\n[")[0].replace("\n", " / ")
    out(type="assistant", message={"content": [{"type": "text", "text": order.replace("; ", "\n")}]})
    out(type="result", subtype="success", is_error=False, result=order.replace("; ", "\n"))
