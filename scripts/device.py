"""Offline debug instrumentation runner. Keeps device evidence outside Git."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
PKG = "com.phoneonly"
HASHES = {
    "0.5B": "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
    "1.5B": "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"
}


def adb(*args, timeout=60, **kw):
    return subprocess.run([*ADB,*args],check=True,timeout=timeout,stdout=subprocess.PIPE,
                          **kw).stdout.decode("utf8", errors="replace").strip()


def shell(*args):
    return adb("shell",*args)


def install_model(path, model):
    name = f"qwen2.5-{model.lower()}-instruct-q4_k_m.gguf"
    file = path/name
    with file.open("rb") as stream:
        if hashlib.file_digest(stream,"sha256").hexdigest() != HASHES[model]:
            raise RuntimeError("model digest mismatch")
    # ADB push is binary-safe on Windows. The staging file is shell-only until removed.
    import secrets
    folder = "/data/local/tmp/phone-only-" + secrets.token_hex(8)
    shell("mkdir -m 700",folder)
    try:
        adb("push",str(file),folder+"/weight",timeout=300)
        shell(f"cat {folder}/weight | run-as {PKG} sh -c 'umask 077; mkdir -p files && cat > files/{name}.part && chmod 600 files/{name}.part'")
    finally:
        shell(f"rm -f {folder}/weight && rmdir {folder}")
    result = shell("run-as",PKG,"sha256sum",f"files/{name}.part")
    if result.split()[0] != HASHES[model]:
        raise RuntimeError("device digest mismatch")
    shell("run-as",PKG,"mv",f"files/{name}.part",f"files/{name}")


def network_state():
    return (shell("cmd connectivity airplane-mode"),shell("settings get global wifi_on"))


def sample(uid, index):
    raw = shell("cat /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6")
    if raw.count("local_address") != 4:
        raise RuntimeError("incomplete socket data")
    rows = [l.split() for l in raw.splitlines() if len(l.split()) > 7 and l.split()[7] == uid]
    rss = shell("dumpsys meminfo com.phoneonly | grep -E 'TOTAL RSS|TOTAL PSS' || true")
    temp = shell("dumpsys battery | grep temperature")
    row = dict(at=time.time(), sockets=[r[2] for r in rows], memory=rss, temperature=temp)
    if index % 5 == 0:
        row["thermal"] = shell("dumpsys thermalservice | grep 'Thermal Status:'")
        row["battery"] = shell("dumpsys batterystats com.phoneonly | grep -E '^  Discharge:|^    Capacity:'")
    return row


def run(mode, model, uid, digest):
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    prefix = RAW / f"{stamp}-{model}-{mode}"
    samples = []
    since = shell("date +%s")
    started = time.monotonic()
    process = subprocess.Popen([*ADB,"shell","am","instrument","-w","-e","model",model,
                                "-e","mode",mode,PKG+"/.DeviceProbe"],stdout=subprocess.PIPE)
    while process.poll() is None:
        samples.append(sample(uid, len(samples)))
        if time.monotonic()-started > 210:
            shell("am force-stop com.phoneonly")
            raise TimeoutError(mode)
        try:
            process.wait(timeout=max(0.01,started+len(samples)-time.monotonic()))
        except subprocess.TimeoutExpired:
            pass
    output = process.communicate()[0].decode("utf8",errors="replace")
    Path(str(prefix)+".log").write_text(
        shell(f"logcat --uid={uid} -d -T {since}.000 -v threadtime"),encoding="utf8")
    if network_state() != ("enabled","0"):
        raise RuntimeError("connectivity changed during test")
    log = dict(offline=True, start=stamp, end=time.time(), mode=mode, model=model, apk=digest, weight=HASHES[model],
               git=subprocess.check_output(["git","rev-parse","HEAD"],cwd=ROOT,text=True).strip(),
               samples=samples,result=output)
    Path(str(prefix)+".json").write_text(json.dumps(log,ensure_ascii=False,indent=2),encoding="utf8")
    print(output,flush=True)
    if (not samples or process.returncode or "INSTRUMENTATION_CODE: -1" not in output
            or any(row["sockets"] for row in samples) or not Path(str(prefix)+".log").stat().st_size):
        raise RuntimeError("probe failed or nonempty socket table for app UID")
    return "outcome=rejected" in output


def trial(mode, model, runner=run):
    digest = hashlib.sha256(APK.read_bytes()).hexdigest()
    actual = shell("pm path com.phoneonly").splitlines()[0].removeprefix("package:")
    if shell("sha256sum",actual).split()[0] != digest:
        raise RuntimeError("installed APK mismatch")
    uid = re.search(r"uid:(\d+)",shell("pm list packages -U com.phoneonly")).group(1)
    original = network_state()
    if original[0] not in ("enabled","disabled") or original[1] not in ("0","1"):
        raise RuntimeError("unknown connectivity state")
    try:
        if original[0] == "disabled":
            shell("cmd connectivity airplane-mode enable")
        shell("svc wifi disable")
        time.sleep(2)
        sim = shell("getprop gsm.sim.state").strip()
        if network_state() != ("enabled","0") or sim not in ("", "ABSENT", "ABSENT,ABSENT"):
            raise RuntimeError("offline prerequisites not met")
        if not sim and "feature:android.hardware.telephony" in shell("pm list features").splitlines():
            raise RuntimeError("unknown SIM state")
        return runner(mode,model,uid,digest)
    finally:
        if original[0] == "disabled":
            shell("cmd connectivity airplane-mode disable")
        shell("svc wifi", "enable" if original[1] == "1" else "disable")
        time.sleep(2)
        if network_state() != original:
            raise RuntimeError("check connectivity restoration")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial",required=True)
    parser.add_argument("--model",choices=list(HASHES),default="0.5B")
    parser.add_argument("--import-dir",type=Path)
    parser.add_argument("--mode",choices=["baseline","budget","invalid","stop","prefill","timeout","grammar","ui"])
    parser.add_argument("--rounds",type=int,choices=[1,5],default=1)
    opt = parser.parse_args()
    ADB = ["adb","-s",opt.serial]
    RAW = ROOT/"reports/device/2026-12-29-001-真机离线推理/raw"
    RAW.mkdir(parents=True,exist_ok=True)
    if opt.import_dir:
        install_model(opt.import_dir,opt.model)
    if opt.mode:
        for index in range(opt.rounds):
            if index:
                time.sleep(600)
            if trial(opt.mode,opt.model):
                break
