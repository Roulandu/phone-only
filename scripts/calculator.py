"""Run a prepared, offline calculator trial. Only the app decides and dispatches keys."""
import argparse
import datetime
import hashlib
import json
import subprocess
import time
import device as d

RAW = d.ROOT / "reports/device/2026-12-29-002-计算器闭环/raw"
TASKS = ["6x9", "3x7", "8x4", "9x5", "4x6"]


def measure(goal, model, uid, digest, directory, mode=None):
    version = subprocess.check_output(["git","rev-parse","HEAD"],text=True,cwd=d.ROOT).strip()
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    filename = directory / f"{stamp}-{model}-{goal}"
    if "com.phoneonly/com.phoneonly.gui.CalculatorAccess" not in d.shell("settings get secure enabled_accessibility_services").split(":"):
        raise RuntimeError("manual service authorization required")
    if "mWakefulness=Awake" not in d.shell("dumpsys power | grep mWakefulness="):
        raise RuntimeError("tablet asleep")
    run_id = str(time.time_ns())
    since = d.shell("date +%s")
    start = time.monotonic()
    d.shell("am start -n com.phoneonly/.BenchActivity --es goal",goal,
            "--es model",model,"--es run",run_id,*(["--activity-multiple-task","--es mode",mode] if mode else []))
    samples = []
    result = {}
    while time.monotonic()-start < 260:
        samples.append(d.sample(uid,len(samples)))
        output = d.shell("run-as com.phoneonly cat cache/trial.json 2>/dev/null || true")
        if output and json.loads(output).get("id") == run_id:
            result = json.loads(output)
            break
        time.sleep(max(0.02,start+len(samples)-time.monotonic()))
    offline = d.network_state() == ("enabled","0")
    log = d.shell(f"logcat --uid={uid} -d -T {since}.000 -v threadtime")
    filename.with_name(filename.name+".log").write_text(log,encoding="utf8")
    record = dict(git=version,apk=digest,model=model,weight=d.HASHES[model],
                  goal=goal,start=stamp,end=time.time(),offline=offline,samples=samples,result=result)
    if mode:
        record["mode"] = mode
    filename.with_name(filename.name+".json").write_text(
        json.dumps(record,ensure_ascii=False,indent=2),encoding="utf8")
    print(stamp,model,goal,result,flush=True)
    if (not offline or not log or not result or any(s["sockets"] for s in samples)
            or result["tx_before"] != result["tx_after"] or result["tx_after"] < 0
            or result["attempts"] or not result["vault"]):
        raise RuntimeError("missing evidence, audit or storage check failed")
    return result


def run(goal, model, uid, digest):
    result = measure(goal,model,uid,digest,RAW)
    if result["status"] == "success":
        steps = result["steps"]
        if (len(steps) != 5 or [s["kind"] for s in steps] != ["click"]*4+["submit"]
                or [s.get("effect") for s in steps[:4]] != ["digit","multiply","digit","final"]
                or [s["outcome"] for s in steps] != ["Changed"]*4+["Verified"]
                or result["peak_kib"] > 1024 * result["limit"]):
            raise RuntimeError("invalid success")
        return True
    return False


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial",required=True)
    parser.add_argument("--formal",action="store_true")
    parser.add_argument("--model",choices=list(d.HASHES),default="1.5B")
    args = parser.parse_args()
    d.ADB = ["adb","-s",args.serial]
    RAW.mkdir(exist_ok=True,parents=True)
    if not args.formal:
        raise SystemExit(0 if d.trial("7x8",args.model,run) else 1)
    if subprocess.check_output(["git","status","--porcelain"],cwd=d.ROOT).strip():
        raise RuntimeError("commit the candidate first")
    version = subprocess.check_output(["git","rev-parse","HEAD"],cwd=d.ROOT)
    apk = hashlib.sha256(d.APK.read_bytes()).hexdigest()
    counts = {}
    for model in ("1.5B","0.5B"):
        counts[model] = 0
        for goal in TASKS:
            if model != "1.5B" or goal != TASKS[0]:
                time.sleep(600)
            if (subprocess.check_output(["git","rev-parse","HEAD"],cwd=d.ROOT) != version
                    or hashlib.sha256(d.APK.read_bytes()).hexdigest() != apk
                    or subprocess.check_output(["git","status","--porcelain"],cwd=d.ROOT).strip()):
                raise RuntimeError("candidate changed")
            counts[model] += int(d.trial(goal,model,run))
    print(counts)
    raise SystemExit(0 if counts["1.5B"] == 5 else 1)
