import os
from pathlib import Path
import subprocess

DEV = os.environ.get("ADB_SERIAL", "").strip()
APK_PATH = str(Path(__file__).resolve().parent / "dist" / "EssentialMedia.apk")
PKG = "com.luca.essentialmedia"
ACC_SVC = f"{PKG}/{PKG}.EssentialKeyService"
NL_SVC = f"{PKG}/{PKG}.MediaNotifService"

def _adb_base():
    return ["adb", "-s", DEV] if DEV else ["adb"]

def adb(args, check=True):
    r = subprocess.run(_adb_base() + args, text=True, capture_output=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args} failed: {r.stderr or r.stdout}")
    return r.stdout.strip()

print("1. Installing APK (user 0 only)...")
try:
    print(adb(["install", "--user", "0", "-r", APK_PATH]))
except RuntimeError as e:
    if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in str(e):
        print("   Signature changed (ephemeral CI keystore) -> uninstalling & reinstalling...")
        print(adb(["uninstall", "--user", "0", PKG], check=False))
        print(adb(["install", "--user", "0", APK_PATH]))
    else:
        raise

print("2. Disabling Essential Recorder & granting permissions...")
for cmd in [
    ["shell", "pm", "disable-user", "--user", "0", "com.nothing.ntessentialrecorder"],
    ["shell", "settings", "put", "secure", "nt_block_essential_key", "0"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.BLUETOOTH_CONNECT"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.BLUETOOTH_SCAN"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.POST_NOTIFICATIONS"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.READ_LOGS"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.WRITE_SECURE_SETTINGS"],
    ["shell", "cmd", "notification", "allow_listener", NL_SVC],
    ["shell", "dumpsys", "deviceidle", "whitelist", f"+{PKG}"],
]:
    print("  ", cmd[1:], "->", adb(cmd, check=False))

acc_cur = adb(["shell", "settings", "get", "secure", "enabled_accessibility_services"])
nl_cur = adb(["shell", "settings", "get", "secure", "enabled_notification_listeners"])
print("Existing ACC:", acc_cur)
print("Existing NL:", nl_cur)

def merge(cur, item):
    if not cur or cur == "null":
        return item
    parts = [p for p in cur.split(":") if p and p != "null"]
    if item not in parts:
        parts.append(item)
    return ":".join(parts)

new_acc = merge(acc_cur, ACC_SVC)
new_nl = merge(nl_cur, NL_SVC)
adb(["shell", "settings", "put", "secure", "enabled_accessibility_services", new_acc])
adb(["shell", "settings", "put", "secure", "accessibility_enabled", "1"])
adb(["shell", "settings", "put", "secure", "enabled_notification_listeners", new_nl])

print("3. Launching MainActivity...")
print(adb(["shell", "am", "start", "-n", f"{PKG}/{PKG}.MainActivity"]))

print("4. Installing & starting detached Pocket Bridge daemon (shell UID 2000)...")
pocket_sh = (
    "#!/system/bin/sh\n"
    "PIDF=/data/local/tmp/essential_pocket.pid\n"
    "if [ -f \"$PIDF\" ]; then\n"
    "  OLD=$(cat \"$PIDF\" 2>/dev/null)\n"
    "  if [ -n \"$OLD\" ] && kill -0 \"$OLD\" 2>/dev/null; then\n"
    "    if tr '\\0' ' ' < \"/proc/$OLD/cmdline\" 2>/dev/null | grep -q \"essential_pocket.sh\"; then\n"
    "      printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
    "      exit 0\n"
    "    fi\n"
    "  fi\n"
    "fi\n"
    "echo $$ > \"$PIDF\"\n"
    "printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
    "(\n"
    "  ME=$$\n"
    "  while kill -0 \"$ME\" 2>/dev/null; do\n"
    "    sleep 30\n"
    "    kill -0 \"$ME\" 2>/dev/null || exit 0\n"
    "    printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
    "  done\n"
    ") &\n"
    "while true; do\n"
    "  TS=$(date +\"%m-%d %H:%M:%S.000\")\n"
    "  logcat -b system -T \"$TS\" -v brief -s NtEssentialKeyImpl:W | while IFS= read -r line; do\n"
    "    case \"$line\" in\n"
    "      *\"not allowed when screen is off\"*)\n"
    "        printf \"PRESS\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
    "        ;;\n"
    "    esac\n"
    "  done\n"
    "  sleep 1\n"
    "done\n"
)
adb(["shell", "pkill -9 -f '[e]ssential_pocket' 2>/dev/null; pkill -9 -f '[N]tEssentialKeyImpl' 2>/dev/null; rm -f /data/local/tmp/essential_pocket.pid; true"], check=False)
r_w = subprocess.run(
    _adb_base() + ["shell", "cat > /data/local/tmp/essential_pocket.sh && chmod 755 /data/local/tmp/essential_pocket.sh"],
    input=pocket_sh,
    text=True,
    capture_output=True,
)
print("  write daemon:", r_w.returncode, r_w.stderr.strip())
adb(["shell", "nohup setsid /data/local/tmp/essential_pocket.sh >/dev/null 2>&1 < /dev/null &"], check=False)

import time
time.sleep(2)
ping = adb(["shell", "printf 'PING\\n' | /system/bin/nc -w 2 127.0.0.1 18765"], check=False)
print("  bridge PING ->", ping)
print("  daemon procs ->", adb(["shell", "ps -A -o PID,UID,ARGS | grep -E 'essential_pocket|logcat'"], check=False))

print("5. Checking User 10 install status...")
print(adb(["shell", "pm", "list", "packages", "--user", "10", PKG], check=False))
