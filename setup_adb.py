import os
from pathlib import Path
import subprocess
import time

DEV = os.environ.get("ADB_SERIAL", "").strip()
APK_PATH = str(Path(__file__).resolve().parent / "dist" / "EssentialMedia.apk")
PKG = "com.luca.essentialmedia"
ACC_SVC = f"{PKG}/{PKG}.EssentialKeyService"
NL_SVC = f"{PKG}/{PKG}.MediaNotifService"


def _adb_base():
    return ["adb", "-s", DEV] if DEV else ["adb"]


def adb(args, check=True, input_text=None):
    cmd = _adb_base() + args
    if input_text is not None:
        r = subprocess.run(cmd, input=input_text.encode("utf-8"), capture_output=True)
        stdout = (r.stdout or b"").decode("utf-8", errors="replace")
        stderr = (r.stderr or b"").decode("utf-8", errors="replace")
    else:
        r = subprocess.run(cmd, text=True, capture_output=True)
        stdout = r.stdout or ""
        stderr = r.stderr or ""
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args} failed: {stderr or stdout}")
    return stdout.strip()


def merge(cur, item):
    if not cur or cur == "null":
        return item
    parts = [p for p in cur.split(":") if p and p != "null"]
    if item not in parts:
        parts.append(item)
    return ":".join(parts)


def build_cleanup_script():
    return (
        "PIDF=/data/local/tmp/essential_pocket.pid\n"
        "FIFO=/data/local/tmp/essential_pocket.fifo\n"
        "kill_pid_and_children() {\n"
        "  _pid=\"$1\"\n"
        "  [ -n \"$_pid\" ] || return 0\n"
        "  [ \"$_pid\" = \"$$\" ] && return 0\n"
        "  pkill -9 -P \"$_pid\" 2>/dev/null\n"
        "  kill -9 \"$_pid\" 2>/dev/null\n"
        "}\n"
        "sweep_pocket() {\n"
        "  pkill -9 -f '[e]ssential_pocket' 2>/dev/null\n"
        "  for p in /proc/[0-9]*; do\n"
        "    pid=${p#/proc/}\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    cmd=$(tr '\\0' ' ' < \"$p/cmdline\" 2>/dev/null)\n"
        "    case \"$cmd\" in\n"
        "      *essential_pocket*)\n"
        "        kill_pid_and_children \"$pid\"\n"
        "        ;;\n"
        "    esac\n"
        "  done\n"
        "}\n"
        "has_pocket() {\n"
        "  if command -v pgrep >/dev/null 2>&1 && pgrep -f '[e]ssential_pocket' >/dev/null 2>&1; then\n"
        "    return 0\n"
        "  fi\n"
        "  for p in /proc/[0-9]*; do\n"
        "    pid=${p#/proc/}\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    cmd=$(tr '\\0' ' ' < \"$p/cmdline\" 2>/dev/null)\n"
        "    case \"$cmd\" in\n"
        "      *essential_pocket*)\n"
        "        return 0\n"
        "        ;;\n"
        "    esac\n"
        "  done\n"
        "  return 1\n"
        "}\n"
        "sweep_logcat() {\n"
        "  pkill -9 -f '[N]tEssentialKeyImpl' 2>/dev/null\n"
        "  for p in /proc/[0-9]*; do\n"
        "    pid=${p#/proc/}\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    cmd=$(tr '\\0' ' ' < \"$p/cmdline\" 2>/dev/null)\n"
        "    case \"$cmd\" in\n"
        "      *logcat*NtEssentialKeyImpl*)\n"
        "        kill -9 \"$pid\" 2>/dev/null\n"
        "        ;;\n"
        "    esac\n"
        "  done\n"
        "  for pid in $(ps -A -o PID,ARGS 2>/dev/null | awk '/[l]ogcat/ && /[N]tEssentialKeyImpl/ {print $1}'); do\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    kill -9 \"$pid\" 2>/dev/null\n"
        "  done\n"
        "}\n"
        "count_logcat() {\n"
        "  _pids=\"\"\n"
        "  for p in /proc/[0-9]*; do\n"
        "    pid=${p#/proc/}\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    cmd=$(tr '\\0' ' ' < \"$p/cmdline\" 2>/dev/null)\n"
        "    case \"$cmd\" in\n"
        "      *logcat*NtEssentialKeyImpl*)\n"
        "        _pids=\"$_pids $pid\"\n"
        "        ;;\n"
        "    esac\n"
        "  done\n"
        "  for pid in $(ps -A -o PID,ARGS 2>/dev/null | awk '/[l]ogcat/ && /[N]tEssentialKeyImpl/ {print $1}'); do\n"
        "    [ \"$pid\" = \"$$\" ] && continue\n"
        "    case \" $_pids \" in\n"
        "      *\" $pid \"*) ;;\n"
        "      *) _pids=\"$_pids $pid\" ;;\n"
        "    esac\n"
        "  done\n"
        "  _cnt=0\n"
        "  for pid in $_pids; do\n"
        "    _cnt=$((_cnt + 1))\n"
        "  done\n"
        "  echo \"$_cnt\"\n"
        "}\n"
        "if [ -f \"$PIDF\" ]; then\n"
        "  OLD=$(cat \"$PIDF\" 2>/dev/null)\n"
        "  kill_pid_and_children \"$OLD\"\n"
        "fi\n"
        "sweep_pocket\n"
        "i=0\n"
        "while [ \"$i\" -lt 15 ] && has_pocket; do\n"
        "  sweep_pocket\n"
        "  sleep 0.2 2>/dev/null || sleep 1\n"
        "  i=$((i + 1))\n"
        "done\n"
        "rm -f \"$PIDF\" \"$FIFO\"\n"
        "j=0\n"
        "rem=$(count_logcat)\n"
        "while [ \"$rem\" -gt 0 ] && [ \"$j\" -lt 10 ]; do\n"
        "  sweep_logcat\n"
        "  rem=$(count_logcat)\n"
        "  [ \"$rem\" -eq 0 ] && break\n"
        "  sleep 0.2 2>/dev/null || sleep 1\n"
        "  j=$((j + 1))\n"
        "done\n"
        "if [ \"$rem\" -gt 0 ]; then\n"
        "  sweep_logcat\n"
        "  rem=$(count_logcat)\n"
        "fi\n"
        "echo \"cleanup_remaining_logcat=$rem\"\n"
    )


def build_pocket_script():
    return (
        "#!/system/bin/sh\n"
        "PIDF=/data/local/tmp/essential_pocket.pid\n"
        "FIFO=/data/local/tmp/essential_pocket.fifo\n"
        "HB_PID=\"\"\n"
        "LOGCAT_PID=\"\"\n"
        "if [ -f \"$PIDF\" ]; then\n"
        "  OLD=$(cat \"$PIDF\" 2>/dev/null)\n"
        "  if [ -n \"$OLD\" ] && [ \"$OLD\" != \"$$\" ] && kill -0 \"$OLD\" 2>/dev/null; then\n"
        "    if tr '\\0' ' ' < \"/proc/$OLD/cmdline\" 2>/dev/null | grep -q \"essential_pocket.sh\"; then\n"
        "      printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        "      exit 0\n"
        "    fi\n"
        "  fi\n"
        "fi\n"
        "cleanup() {\n"
        "  trap - EXIT INT TERM HUP\n"
        "  if [ -n \"$LOGCAT_PID\" ]; then\n"
        "    kill -9 \"$LOGCAT_PID\" 2>/dev/null\n"
        "    wait \"$LOGCAT_PID\" 2>/dev/null\n"
        "    LOGCAT_PID=\"\"\n"
        "  fi\n"
        "  if [ -n \"$HB_PID\" ]; then\n"
        "    kill -9 \"$HB_PID\" 2>/dev/null\n"
        "    wait \"$HB_PID\" 2>/dev/null\n"
        "    HB_PID=\"\"\n"
        "  fi\n"
        "  pkill -9 -f '[N]tEssentialKeyImpl' 2>/dev/null\n"
        "  rm -f \"$FIFO\" \"$PIDF\"\n"
        "}\n"
        "trap 'cleanup; exit 0' INT TERM HUP\n"
        "trap 'cleanup' EXIT\n"
        "echo $$ > \"$PIDF\"\n"
        "pkill -9 -f '[N]tEssentialKeyImpl' 2>/dev/null\n"
        "for p in /proc/[0-9]*; do\n"
        "  pid=${p#/proc/}\n"
        "  [ \"$pid\" = \"$$\" ] && continue\n"
        "  cmd=$(tr '\\0' ' ' < \"$p/cmdline\" 2>/dev/null)\n"
        "  case \"$cmd\" in\n"
        "    *logcat*NtEssentialKeyImpl*)\n"
        "      kill -9 \"$pid\" 2>/dev/null\n"
        "      ;;\n"
        "  esac\n"
        "done\n"
        "printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        "(\n"
        "  ME=$$\n"
        "  while kill -0 \"$ME\" 2>/dev/null; do\n"
        "    sleep 30\n"
        "    kill -0 \"$ME\" 2>/dev/null || exit 0\n"
        "    printf \"HELLO\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        "  done\n"
        ") &\n"
        "HB_PID=$!\n"
        "while true; do\n"
        "  rm -f \"$FIFO\"\n"
        "  mkfifo \"$FIFO\" || { sleep 1; continue; }\n"
        "  TS=$(date +\"%m-%d %H:%M:%S.000\")\n"
        "  logcat -b system -T \"$TS\" -v brief -s NtEssentialKeyImpl:W > \"$FIFO\" 2>/dev/null &\n"
        "  LOGCAT_PID=$!\n"
        "  while IFS= read -r line; do\n"
        "    case \"$line\" in\n"
        "      *\"not allowed when screen is off\"*)\n"
        "        printf \"PRESS\\n\" | /system/bin/nc -w 1 127.0.0.1 18765 >/dev/null 2>&1\n"
        "        ;;\n"
        "    esac\n"
        "  done < \"$FIFO\"\n"
        "  if [ -n \"$LOGCAT_PID\" ]; then\n"
        "    kill -9 \"$LOGCAT_PID\" 2>/dev/null\n"
        "    wait \"$LOGCAT_PID\" 2>/dev/null\n"
        "    LOGCAT_PID=\"\"\n"
        "  fi\n"
        "  rm -f \"$FIFO\"\n"
        "  sleep 1\n"
        "done\n"
    )


def main():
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

    new_acc = merge(acc_cur, ACC_SVC)
    new_nl = merge(nl_cur, NL_SVC)
    adb(["shell", "settings", "put", "secure", "enabled_accessibility_services", new_acc])
    adb(["shell", "settings", "put", "secure", "accessibility_enabled", "1"])
    adb(["shell", "settings", "put", "secure", "enabled_notification_listeners", new_nl])

    print("3. Launching MainActivity...")
    print(adb(["shell", "am", "start", "-n", f"{PKG}/{PKG}.MainActivity"]))

    print("4. Installing & starting detached Pocket Bridge daemon (shell UID 2000)...")
    cleanup_sh = build_cleanup_script()
    cleanup_out = adb(["shell", "sh -s"], check=False, input_text=cleanup_sh)
    print("  cleanup:", cleanup_out)

    pocket_sh = build_pocket_script()
    adb(
        ["shell", "cat > /data/local/tmp/essential_pocket.sh && chmod 755 /data/local/tmp/essential_pocket.sh"],
        check=True,
        input_text=pocket_sh,
    )
    print("  write daemon: ok")
    adb(["shell", "nohup setsid /data/local/tmp/essential_pocket.sh >/dev/null 2>&1 < /dev/null &"], check=False)

    time.sleep(2)
    ping = adb(["shell", "printf 'PING\\n' | /system/bin/nc -w 2 127.0.0.1 18765"], check=False)
    print("  bridge PING ->", ping)
    print("  daemon procs ->", adb(["shell", "ps -A -o PID,UID,ARGS | grep -E 'essential_pocket|logcat'"], check=False))

    print("5. Checking User 10 install status...")
    print(adb(["shell", "pm", "list", "packages", "--user", "10", PKG], check=False))


if __name__ == "__main__":
    main()
