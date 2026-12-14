import subprocess

DEV = "001451559003283"
PKG = "com.luca.essentialmedia"
ACC_SVC = f"{PKG}/{PKG}.EssentialKeyService"
NL_SVC = f"{PKG}/{PKG}.MediaNotifService"

def adb(args, check=True):
    r = subprocess.run(["adb", "-s", DEV] + args, text=True, capture_output=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args} failed: {r.stderr or r.stdout}")
    return r.stdout.strip()

print("1. Installing APK...")
try:
    print(adb(["install", "-r", r"C:\Users\lucaf\.gemini\antigravity\scratch\nothing_key_ctl\dist\EssentialMedia.apk"]))
except RuntimeError as e:
    if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in str(e):
        print("   Signature changed (ephemeral CI keystore) -> uninstalling & reinstalling...")
        print(adb(["uninstall", PKG], check=False))
        print(adb(["install", r"C:\Users\lucaf\.gemini\antigravity\scratch\nothing_key_ctl\dist\EssentialMedia.apk"]))
    else:
        raise

print("2. Disabling Essential Recorder & granting permissions...")
for cmd in [
    ["shell", "pm", "disable-user", "--user", "0", "com.nothing.ntessentialrecorder"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.BLUETOOTH_CONNECT"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.BLUETOOTH_SCAN"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.POST_NOTIFICATIONS"],
    ["shell", "pm", "grant", "--user", "0", PKG, "android.permission.READ_LOGS"],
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
print("4. Checking User 10 install status...")
print(adb(["shell", "pm", "list", "packages", "--user", "10", PKG], check=False))
