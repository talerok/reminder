"""Launch each black-box alarm test in a new, temporary Android emulator."""
import argparse
import os
from pathlib import Path
import platform
import shutil
import socket
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
TEST = ROOT / "scripts" / "verify_delivery.py"
SCENARIOS = ("retry", "locked-boot", "boot-deadline", "locked-no-tone", "light", "deep-regrant")


def free_port():
    for port in range(5580, 5680, 2):
        with socket.socket() as console, socket.socket() as bridge:
            try:
                console.bind(("127.0.0.1", port))
                bridge.bind(("127.0.0.1", port + 1))
            except OSError:
                continue
            return port
    raise RuntimeError("No free emulator port")


def run(scenario, apk, image):
    port = free_port()
    name = f"ReminderProof{port}"
    serial = f"emulator-{port}"
    report = ROOT / "build" / "reports" / "delivery" / apk.stem / (scenario + ".json")
    report.parent.mkdir(parents=True, exist_ok=True)
    # A previous success must not appear to belong to a failed rerun.
    report.unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="reminder-delivery-") as directory:
        env = dict(os.environ, ANDROID_AVD_HOME=directory, ANDROID_SERIAL=serial)
        subprocess.run(["avdmanager", "create", "avd", "--name", name, "--package", image,
                        "--device", "pixel_6"], input="no\n", text=True, check=True, env=env)
        with open(Path(directory) / "emulator.log", "w") as log:
            emulator = subprocess.Popen(
                ["emulator", "-avd", name, "-port", str(port), "-no-window", "-no-snapshot",
                 "-no-boot-anim", "-no-audio", "-gpu", "swiftshader_indirect", "-cores", "2",
                 "-memory", "2048"], env=env, stdout=log, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 120
                while time.monotonic() < deadline:
                    if emulator.poll() is not None:
                        raise RuntimeError((Path(directory) / "emulator.log").read_text()[-1600:])
                    state = subprocess.run(["adb", "-s", serial, "shell", "getprop", "sys.boot_completed"],
                                           env=env, capture_output=True, timeout=15, text=True)
                    if state.stdout.strip() == "1":
                        break
                    time.sleep(1)
                else:
                    raise RuntimeError("Emulator boot timed out")
                subprocess.run([sys.executable, "-B", "-u", str(TEST), scenario, str(apk), str(report)],
                               env=env, check=True, timeout=660)
                print("Report", report, flush=True)
            finally:
                # Only stop the emulator process created in this temporary directory.
                if emulator.poll() is None:
                    emulator.terminate()
                    try:
                        emulator.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        emulator.kill()
                        emulator.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--case", choices=(*SCENARIOS, "immediate-reboot"),
                        action="append", dest="cases")
    abi = "arm64-v8a" if platform.machine() in ("arm64", "aarch64") else "x86_64"
    parser.add_argument("--image", default="system-images;android-37.0;default;" + abi)
    args = parser.parse_args()
    for executable in ("adb", "avdmanager", "emulator"):
        if not shutil.which(executable):
            parser.error(f"{executable} is missing from PATH")
    if not args.apk.is_file() or args.apk.suffix != ".apk":
        parser.error("Provide the signed Reminder APK")
    failures = []
    for scenario in args.cases or SCENARIOS:
        print("Running", scenario, flush=True)
        try:
            run(scenario, args.apk.resolve(), args.image)
        except (RuntimeError, subprocess.SubprocessError) as error:
            print("FAIL", scenario, error, file=sys.stderr)
            failures.append(scenario)
    if failures:
        raise SystemExit("Delivery checks failed: " + ", ".join(failures))


if __name__ == "__main__":
    main()
