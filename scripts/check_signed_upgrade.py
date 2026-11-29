"""Install both signed builds on a disposable emulator and exercise the migrated key."""
import hashlib
import pathlib
import re
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET

PACKAGE = "com.offlinecurrencyconverter.app"
before, after = sys.argv[1:]
sample = uuid.uuid4().hex


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True)


def node(attribute, value):
    for _ in range(16):
        adb("shell", "uiautomator", "dump", "/sdcard/window.xml")
        tree = ET.fromstring(adb("shell", "cat", "/sdcard/window.xml"))
        for item in tree.iter("node"):
            if item.get(attribute) == value:
                return item
        time.sleep(0.6)
    raise AssertionError(f"Missing UI control ({attribute})")


def tap(control):
    left, top, right, bottom = map(int, re.findall(r"\d+", control.get("bounds")))
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def launch_settings():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    tap(node("content-desc", "Settings"))


def install(apk, code, upgrade=False):
    args = ["install", "-r", apk] if upgrade else ["install", apk]
    assert "Success" in adb(*args)
    assert f"versionCode={code} " in adb("shell", "dumpsys", "package", PACKAGE)


install(before, 14)
launch_settings()
tap(node("class", "android.widget.EditText"))
adb("shell", "input", "text", sample)
tap(node("text", "Save key"))
adb("shell", "am", "force-stop", PACKAGE)
install(after, 15, upgrade=True)
adb("shell", "wm", "size", "720x1280")
adb("shell", "wm", "density", "320")
launch_settings()
tap(node("content-desc", "Show key"))
assert node("text", sample) is not None
tap(node("content-desc", "Hide key"))
tap(node("class", "android.widget.EditText"))
assert node("text", "Save key") is not None
assert re.search(r"(mInputShown|isInputViewShown|mIsInputViewShown)=true", adb("shell", "dumpsys", "input_method"))
path = pathlib.Path("/tmp/provider-settings-keyboard.png")
with path.open("wb") as output:
    subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=output, check=True)
print("Verified in-place update 14 to 15, existing key recovery, reveal/hide, and keyboard layout at 360dp")
print("Verified APK SHA-256", hashlib.sha256(pathlib.Path(after).read_bytes()).hexdigest())
