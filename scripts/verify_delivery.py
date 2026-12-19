"""Black-box delivery tests on disposable AVDs. Run via run_delivery_tests.py."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import time

from test_background_alarm import SERIAL, adb, alarm_times, click, node, shell, wait_for

PACKAGE = "dev.reminder"
SERVICE = "dev.reminder/.alarm.RingService"
SNOOZE = "Отложить на 10 минут"
TITLE = "Проверка сигнала"
MAX_START_MS = 15_000


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def now():
    return int(shell("date", "+%s%3N"))


def pid():
    return adb("shell", "pidof", PACKAGE, check=False)


def ringing():
    return any("ServiceRecord{" in line and SERVICE in line
               for line in shell("dumpsys", "activity", "services", PACKAGE).splitlines())


def playing(process):
    for line in shell("dumpsys", "audio").splitlines():
        if ("AudioPlaybackConfiguration piid:" in line and "usage=USAGE_ALARM" in line
                and "state:started" in line and f"/{process} " in line):
            return True
    return False


def locked():
    return "0=RUNNING_LOCKED" in shell("dumpsys", "user")


def sleep_display():
    shell("input", "keyevent", "KEYCODE_SLEEP")
    wait_for("display asleep", lambda: "mWakefulness=Asleep" in shell("dumpsys", "power"))


def check_schedule(expected=None):
    def pair():
        alarms = alarm_times(PACKAGE)
        if len(alarms) == 2:
            deadline, exact = alarms[0]
            if exact and alarms[1] == (deadline + 120_000, False):
                return deadline
        return None

    due = wait_for("one exact alarm plus its two-minute backup", pair, timeout=12)
    if expected is not None:
        require(due == expected, f"Deadline changed: {expected} -> {due}")
    return due


def schedule(wait_for_package=False, approximate=False):
    for permission in ("SCHEDULE_EXACT_ALARM", "USE_FULL_SCREEN_INTENT"):
        mode = "deny" if approximate and permission == "SCHEDULE_EXACT_ALARM" else "allow"
        shell("cmd", "appops", "set", PACKAGE, permission, mode)
    shell("am", "start", "-W", "-n", PACKAGE + "/dev.reminder.ui.MainActivity")
    if wait_for_package:
        # An immediate adb reboot can lose the system's first-launch marker.
        # Let Android persist the package state before scheduling the real reminder.
        time.sleep(20)
        require("stopped=false" in shell("dumpsys", "package", PACKAGE), "App in stopped state")
    click("Настройки сигналов", PACKAGE)
    before = now()
    click("Создать тест через 1–2 мин", PACKAGE)
    after = now()
    wait_for("saved reminder", lambda: node(TITLE, PACKAGE))
    if approximate:
        alarms = wait_for("approximate alarm", lambda: alarm_times(PACKAGE))
        require(len(alarms) == 1 and not alarms[0][1], "Expected only an approximate alarm")
        due = alarms[0][0]
    else:
        due = check_schedule()
    require(due % 60_000 == 0 and before // 60_000 + 2 <= due // 60_000 <= after // 60_000 + 2,
            "Test alarm is not scheduled for the requested minute")
    shell("input", "keyevent", "KEYCODE_HOME")
    sleep_display()
    return due


def in_light_idle():
    return shell("cmd", "deviceidle", "get", "light") == "IDLE"


def kill_and_idle(light):
    old = wait_for("cached app", pid)

    def kill():
        shell("am", "kill", "--user", "0", PACKAGE)
        return not pid()

    wait_for("process death", kill)
    if not light:
        print("Process exited. Waiting for cold start.", flush=True)
        return old
    shell("cmd", "deviceidle", "enable", "light")
    shell("dumpsys", "battery", "unplug")
    shell("cmd", "deviceidle", "force-idle", "light")
    wait_for("Light Doze after process death", in_light_idle, timeout=8)
    require(not pid(), "App restarted before alarm")
    print("Process exited. Device entered light idle.", flush=True)
    return old


def restore_exact_from_idle(due):
    shell("cmd", "deviceidle", "enable", "deep")
    shell("dumpsys", "battery", "unplug")
    print(shell("cmd", "deviceidle", "force-idle", "deep"), flush=True)
    wait_for("deep Doze", lambda: shell("cmd", "deviceidle", "get", "deep") == "IDLE", timeout=8)
    require(not pid(), "Unexpected process before access grant")
    require("mWakefulness=Asleep" in shell("dumpsys", "power"), "Screen on before grant")
    # Use the real permission change broadcast. No explicit app launch.
    shell("cmd", "appops", "set", PACKAGE, "SCHEDULE_EXACT_ALARM", "allow")
    check_schedule(due)
    state = shell("cmd", "deviceidle", "get", "deep")
    print("Exact alarm restored. Power state after grant:", state, flush=True)
    return state


def reboot_before_unlock(due, crossing=False):
    old_boot = shell("cat", "/proc/sys/kernel/random/boot_id")
    if crossing:
        # Time passes normally. Start reboot two seconds before the scheduled minute.
        time.sleep(max(0, (due - now()) / 1000 - 2))
        require(now() < due and not ringing(), "Already due before reboot")
    adb("reboot")
    time.sleep(3)
    adb("wait-for-device")
    wait_for("new boot", lambda: shell("cat", "/proc/sys/kernel/random/boot_id") != old_boot)
    wait_for("locked boot", locked, timeout=45)
    wait_for("system boot", lambda: shell("getprop", "sys.boot_completed") == "1", timeout=50)
    require("stopped=false" in shell("dumpsys", "package", PACKAGE),
            "Android marked package stopped after reboot. No boot broadcast can reach it.")
    if crossing:
        ready = now()
        require(ready > due and locked(), "The deadline did not fall within locked boot")
        return ready
    check_schedule(due)
    require(locked() and now() < due, "Schedule was not restored before first unlock and deadline")
    sleep_display()
    print("Reboot complete. Schedule restored while credential storage is locked.", flush=True)


def observe(due, old=None, private=False, light=False):
    remaining = (due - now()) / 1000
    print(f"Waiting {remaining:.1f}s for {due}", flush=True)
    require(remaining > 0, "Test setup missed the deadline")
    # Keep adb quiet during sleep and avoid polling the alarm service for minutes.
    time.sleep(max(0, remaining - 4))
    require("mWakefulness=Asleep" in shell("dumpsys", "power"), "Display woke before alarm")
    power_state = shell("cmd", "deviceidle", "get", "deep")
    if light:
        require(in_light_idle(), "Device left light idle before delivery")
    require(not ringing(), "Service already active before deadline")
    if old:
        require(not pid(), "Process was already alive before the deadline")
    return verify_ring(due, power_state, old, private)


def verify_ring(due, power_state, old=None, private=False, ready=None):
    wait_for("ring service", ringing, timeout=22)
    service_delay = now() - due
    current = wait_for("alarm process", pid)
    require(old != current, "Expected a new process")
    wait_for("active USAGE_ALARM audio owned by Reminder", lambda: playing(current), timeout=10)
    audio_delay = now() - due
    wait_for("fullscreen action", lambda: node(SNOOZE, PACKAGE), timeout=12)
    screen_delay = now() - due
    require("mWakefulness=Awake" in shell("dumpsys", "power"), "Display did not turn on")
    if private:
        require(locked() and node("Напоминание", PACKAGE) and not node(TITLE, PACKAGE),
                "Direct Boot must hide the title before the first unlock")
    else:
        require(node(TITLE, PACKAGE), "Wrong title")
    boot_delay = 0 if ready is None else ready - due
    for observed in (service_delay, audio_delay, screen_delay):
        require(0 <= observed <= boot_delay + MAX_START_MS, f"Outside delivery tolerance: {observed}ms")
    retry = check_schedule()
    require(300_000 <= retry - due <= 300_000 + boot_delay + MAX_START_MS, "Incorrect automatic retry")
    result = dict(due_ms=due, service_ms=service_delay, playback_ms=audio_delay,
                  fullscreen_ms=screen_delay, retry_ms=retry, before_unlock=private, deep_before_delivery=power_state)
    if ready is not None:
        result["boot_ready_ms"] = ready - due
    print(json.dumps(result), flush=True)
    return result


def failure_state():
    # Keep only delivery metadata. Never include a hierarchy, title or URI.
    try:
        process = pid()
        lines = shell("dumpsys", "audio").splitlines()
        return dict(locked=locked(), process=process, service=ringing(),
                    alarm_sound_configured=shell("settings", "get", "system", "alarm_alert") not in ("", "null"),
                    alarm_volume=shell("settings", "get", "system", "volume_alarm"),
                    exact_alarms=alarm_times(PACKAGE),
                    playback=[line.strip() for line in lines if "AudioPlaybackConfiguration piid:" in line
                              and f"/{process} " in line and "USAGE_ALARM" in line],
                    stopped="stopped=true" in shell("dumpsys", "package", PACKAGE))
    except Exception as error:
        return {"error": type(error).__name__}


def complete():
    current = pid()
    click("Готово", PACKAGE)
    wait_for("service and audio stop", lambda: not ringing() and not playing(current))
    wait_for("all Reminder alarms cancelled", lambda: not alarm_times(PACKAGE))
    time.sleep(2)
    require(not ringing() and not alarm_times(PACKAGE), "Unexpected restart after completion")


def run(scenario, apk):
    require(re.fullmatch(r"emulator-\d+", SERIAL) and shell("getprop", "ro.boot.qemu") == "1",
            "A disposable emulator is required")
    require(adb("emu", "avd", "name").splitlines()[0] == "ReminderProof" + SERIAL.split("-")[1],
            "Refusing to modify an unrelated emulator")
    require(shell("getprop", "ro.build.version.sdk") == "37" and shell("am", "get-current-user") == "0",
            "Expected API 37 owner profile")
    require(not shell("pm", "list", "packages", PACKAGE), "Use a clean image")
    require("Success" in adb("install", "-R", "-g", str(apk)), "APK installation failed")
    require("package:" + PACKAGE in shell("pm", "list", "packages", PACKAGE).splitlines(),
            "Wrong package")
    result = dict(scenario=scenario, sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                  android=shell("getprop", "ro.build.fingerprint"), attempts=[])
    reboot = scenario in ("locked-boot", "immediate-reboot", "locked-no-tone", "boot-deadline")
    if reboot:
        require("set" in shell("locksettings", "set-pin", "473829").lower(), "Could not set test PIN")
    due = schedule(reboot and scenario != "immediate-reboot", scenario == "deep-regrant")
    if scenario == "boot-deadline":
        ready = reboot_before_unlock(due, crossing=True)
        state = shell("cmd", "deviceidle", "get", "deep")
        result["attempts"].append(verify_ring(due, state, private=True, ready=ready))
    elif reboot:
        reboot_before_unlock(due)
        if scenario == "locked-no-tone":
            # Simulate the missing alarm URI seen on fresh, still locked API 37 images.
            shell("settings", "delete", "system", "alarm_alert")
            require(shell("settings", "get", "system", "alarm_alert") == "null", "Failed to remove tone")
            require(int(shell("settings", "get", "system", "volume_alarm")) > 0, "Alarm stream muted")
        result["attempts"].append(observe(due, private=True))
    elif scenario == "deep-regrant":
        kill_and_idle(False)
        result["deep_after_grant"] = restore_exact_from_idle(due)
        result["attempts"].append(observe(due))
    else:
        old = kill_and_idle(scenario == "light")
        first = observe(due, old, light=scenario == "light")
        result["attempts"].append(first)
        if scenario == "light":
            shell("dumpsys", "deviceidle", "unforce")
            shell("dumpsys", "battery", "reset")
        if scenario == "retry":
            current = pid()
            wait_for("unanswered session to stop", lambda: not ringing() and not playing(current), timeout=75)
            stop = now() - first["retry_ms"] + 300_000
            require(58_000 <= stop <= 70_000, f"Unexpected session duration: {stop}ms")
            result["unanswered_stop_ms"] = stop
            check_schedule(first["retry_ms"])
            sleep_display()
            print(f"Audio stopped after {stop}ms. No answer sent.", flush=True)
            result["attempts"].append(observe(first["retry_ms"]))
    complete()
    result["confirmed_and_cancelled"] = True
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("scenario", choices=["retry", "locked-boot", "light", "immediate-reboot", "deep-regrant", "locked-no-tone", "boot-deadline"])
    parser.add_argument("apk", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    args.report.parent.mkdir(exist_ok=True, parents=True)
    try:
        evidence = run(args.scenario, args.apk)
    except Exception as error:
        failure = dict(scenario=args.scenario, sha256=hashlib.sha256(args.apk.read_bytes()).hexdigest(),
                       error=str(error), diagnostics=failure_state(), confirmed_and_cancelled=False)
        args.report.write_text(json.dumps(failure, indent=2) + "\n")
        raise
    args.report.write_text(json.dumps(evidence, indent=2) + "\n")
    print("PASS", args.scenario)
