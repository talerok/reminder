"""Run against an unlocked, disposable API 37 emulator with a stock alarm tone."""
import json
import os
from pathlib import Path
import re
import subprocess
import time
from xml.etree import ElementTree

PACKAGE = "dev.reminder.coverage"
APK_DIR = Path(__file__).resolve().parents[1] / "app/build/outputs/apk/debug"
SERIAL = os.environ.get("ANDROID_SERIAL", "")


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True,
                          text=True, timeout=30, check=check).stdout.strip()


def shell(*args):
    return adb("shell", *args)


def wait_for(description, probe, timeout=20):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = probe()
        if value:
            return value
        time.sleep(0.5)
    raise AssertionError("Timed out waiting for " + description)


def process():
    return adb("shell", "pidof", PACKAGE, check=False)


def node(label, package=PACKAGE):
    output = adb("exec-out", "uiautomator", "dump", "/dev/tty", check=False)
    if "</hierarchy>" not in output:
        return None
    tree = ElementTree.fromstring(output.split("</hierarchy>")[0] + "</hierarchy>")
    for item in tree.iter("node"):
        if item.get("package") == package and label in (item.get("text"), item.get("content-desc")):
            return item.get("bounds")
    return None


def click(label, package=PACKAGE):
    bounds = wait_for(label, lambda: node(label, package))
    left, top, right, bottom = map(int, re.findall(r"\d+", bounds))
    shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def alarm_times(package):
    """Read pending wakeups tagged by Reminder, excluding history and app allowlists."""
    lines = shell("dumpsys", "alarm").splitlines()
    result = []
    for index, line in enumerate(lines[:-2]):
        record = re.search(r"RTC_WAKEUP #\d+: Alarm\{.*origWhen (\d+) .* " + re.escape(package) + r"\}", line)
        if record and "tag=*walarm*:dev.reminder.WAKE" in lines[index + 1]:
            result.append((int(record[1]), " window=0 " in lines[index + 2]))
    return sorted(result)


def exact_times(package):
    return [at for at, exact in alarm_times(package) if exact]


def test_background_alarm():
    if not re.fullmatch(r"emulator-\d+", SERIAL) or shell("getprop", "ro.boot.qemu") != "1":
        raise RuntimeError("Set ANDROID_SERIAL to a disposable Android emulator")
    if shell("getprop", "ro.build.version.sdk") != "37" or shell("am", "get-current-user") != "0":
        raise RuntimeError("Use the owner profile of an API 37 emulator")
    metadata = json.loads((APK_DIR / "output-metadata.json").read_text())
    if metadata["applicationId"] != PACKAGE:
        raise RuntimeError("Build with ./gradlew -Pcoverage :app:assembleDebug first")
    if shell("pm", "list", "packages", PACKAGE):
        raise RuntimeError("Use a fresh emulator without an existing coverage installation")
    apk = APK_DIR / metadata["elements"][0]["outputFile"]
    if "Success" not in adb("install", "-R", "-g", str(apk)):
        raise RuntimeError("Installation failed")
    try:
        for access in ("SCHEDULE_EXACT_ALARM", "USE_FULL_SCREEN_INTENT"):
            shell("cmd", "appops", "set", PACKAGE, access, "allow")
        shell("am", "start", "-W", "-n", PACKAGE + "/dev.reminder.ui.MainActivity")
        click("Настройки сигналов")
        click("Создать тест через 1–2 мин")
        wait_for("saved test reminder", lambda: node("Проверка сигнала"))
        wait_for("exact alarm", lambda: exact_times(PACKAGE))
        old = wait_for("running app", process)
        shell("input", "keyevent", "KEYCODE_HOME")
        shell("input", "keyevent", "KEYCODE_SLEEP")

        def kill_cached():
            shell("am", "kill", "--user", "0", PACKAGE)
            return not process()

        wait_for("cached process to exit", kill_cached)
        print("Process", old, "exited. Waiting for the scheduled alarm.", flush=True)
        wait_for("foreground service", lambda: "dev.reminder.alarm.RingService" in
                 shell("dumpsys", "activity", "services", PACKAGE), timeout=145)
        new = wait_for("restarted app", process)
        if old == new:
            raise AssertionError("Process was not replaced")
        wait_for("alarm activity", lambda: node("Отложить на 10 минут"))
        click("Готово")
        wait_for("ring service to stop", lambda: "dev.reminder.alarm.RingService" not in
                 shell("dumpsys", "activity", "services", PACKAGE))
        print("PASS. Alarm opened in process", new, "and the service stopped after confirmation.")
    finally:
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        adb("uninstall", PACKAGE)


if __name__ == "__main__":
    test_background_alarm()
