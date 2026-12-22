#!/data/data/com.termux/files/usr/bin/bash
# Installs everything Phone Pilot needs inside Termux. Safe to run again.
set -euo pipefail

# Everything is in a function so that "curl | bash" reads the whole script before running it.
main() {
RAW="https://raw.githubusercontent.com/brijeshch8482/phone-pilot/main/bridge"

if [ -z "${PREFIX:-}" ] || ! command -v pkg >/dev/null; then
  echo "Run this inside Termux (install it from F-Droid)." >&2
  exit 1
fi

echo "[1/4] Updating Termux"
pkg update -y
# Upgrade everything first: mixing old and new Termux packages breaks tools such as curl.
apt-get -y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold full-upgrade
pkg install -y proot-distro curl

in_ubuntu() { proot-distro login ubuntu -- "$@"; }

echo "[2/4] Installing Ubuntu (this can take a few minutes)"
in_ubuntu true 2>/dev/null || proot-distro install ubuntu
in_ubuntu bash -c 'export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y curl ca-certificates python3'

echo "[3/4] Installing Claude Code"
in_ubuntu bash -c 'set -o pipefail; [ -x "$HOME/.local/bin/claude" ] || curl -fsSL https://claude.ai/install.sh | bash'
in_ubuntu bash -c '"$HOME/.local/bin/claude" --version'

echo "[4/4] Installing the bridge"
in_ubuntu bash -c "mkdir -p \"\$HOME/.phone-pilot\" && chmod 700 \"\$HOME/.phone-pilot\" && curl -fsSL '$RAW/bridge.py' -o \"\$HOME/.phone-pilot/bridge.py\""

cat > "$PREFIX/bin/phone-pilot" <<'LAUNCHER'
#!/data/data/com.termux/files/usr/bin/bash
# phone-pilot [login | pair | --model NAME]
case "${1:-}" in
  login) exec proot-distro login ubuntu -- bash -c 'exec "$HOME/.local/bin/claude"' ;;
  pair) ;;
  *) termux-wake-lock 2>/dev/null || true; trap 'termux-wake-unlock 2>/dev/null || true' EXIT ;;
esac
proot-distro login ubuntu -- bash -c 'exec python3 "$HOME/.phone-pilot/bridge.py" "$@"' phone-pilot "$@"
LAUNCHER
chmod +x "$PREFIX/bin/phone-pilot"

cat <<'DONE'

Installed. Next:
  1. phone-pilot login   Sign in with your Claude subscription, then type /exit
  2. phone-pilot pair    Paste the pairing code from the app
  3. phone-pilot         Start, and leave Termux open
DONE
}

# The installers must not read the script itself as their input.
main </dev/null
