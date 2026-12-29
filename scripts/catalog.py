"""Observe the two offline layouts. No host interaction with task controls."""
import argparse
import hashlib
import json
import statistics
import datetime
import subprocess
import time
import calculator
import device as d

RAW = d.ROOT / "reports/device/2026-12-29-004-通用界面操作/raw"
CASES = [("search","PLUM3"), ("browse","PEAR2"), ("search","PEAR1"),
         ("browse","MINT3"), ("search","MINT1")]


def trial(case, model, uid, digest):
    mode, goal = case
    result = calculator.measure(goal,model,uid,digest,RAW,mode)
    return score(mode,result)


def score(mode,result):
    steps = result.get("steps",[])
    if mode not in ("search","browse") or len(steps)>5 or [s.get("step") for s in steps]!=list(range(1,len(steps)+1)):
        raise RuntimeError("invalid step count")
    if result["status"]!="success":
        return False
    if any("execute_ms" in s for s in steps if s.get("error")=="choice_mismatch"):
        raise RuntimeError("rejected choice must never be dispatched")
    sequence = [s["kind"] for s in steps if s["outcome"]!="Retry"]
    expected = ["type","click","back","submit"] if mode=="search" else ["swipe","click","wait","submit"]
    if (sequence!=expected or steps[-1]["outcome"]!="Verified" or
            any(s["outcome"] not in ("Changed","Retry") for s in steps[:-1]) or
            any(not (0 <= s["verify_ms"] <= 3000 and s["execute_ms"] >= 0) or s.get("passive")
                for s in steps if s["outcome"]=="Changed") or
            result["configuration"]!="CPU/4/2048/F16/42" or result["peak_kib"] > 1024 * result["limit"]):
        raise RuntimeError("invalid success evidence")
    return True


def snapshot():
    if subprocess.check_output(["git","status","--porcelain"],cwd=d.ROOT).strip():
        raise RuntimeError("dirty candidate")
    return (subprocess.check_output(["git","rev-parse","HEAD"],cwd=d.ROOT),
            hashlib.sha256(d.APK.read_bytes()).hexdigest())


def summarize(candidate, apk):
    expected = [(model,mode,goal) for model in ("1.5B","0.5B") for mode,goal in CASES]
    totals = {"1.5B": [], "0.5B": []}
    files = []
    last = None
    ids = set()
    for path in sorted(RAW.glob("*.json")):
        x = json.loads(path.read_bytes())
        if x["git"]!=candidate:
            continue
        model = x["model"]
        if not expected or expected.pop(0)!=(model,x["mode"],x["goal"]):
            raise ValueError("unexpected group or order")
        if x["apk"]!=apk or x["weight"]!=d.HASHES[model]:
            raise ValueError("unexpected APK or model")
        start = datetime.datetime.strptime(x["start"],"%Y%m%d-%H%M%S-%f").timestamp()
        if x["end"]<=start or (last is not None and start-last<600):
            raise ValueError("invalid time or cooldown")
        last = x["end"]
        log = path.with_suffix(".log")
        if not log.stat().st_size:
            raise ValueError("missing log")
        for item in (path,log):
            files.append(hashlib.sha256(item.read_bytes()).hexdigest()+"  "+item.name)
        samples = x["samples"]
        r = x["result"]
        if (not samples or not x["offline"] or any(s["sockets"] for s in samples)
                or not all(s["thermal"] and s["battery"] for s in samples[::5])
                or not r["vault"] or r["attempts"] or r["tx_before"]!=r["tx_after"] or r["tx_after"]<0
                or r["id"] in ids):
            raise ValueError("invalid audit evidence")
        ids.add(r["id"])
        ok = score(x["mode"],r)
        duration = sum(s.get("elapsed_ms",0) for s in r.get("steps",[]))
        totals[model].append(duration if ok else None)
        print(model,x["mode"],r["status"],len(r.get("steps",[])),duration)
    if expected:
        raise ValueError("incomplete group")
    for model,times in totals.items():
        good = [n for n in times if n is not None]
        print(model,len(good),"/",len(times),"successful median ms",statistics.median(good) if good else "-")
    index = RAW.parent/("index-"+candidate[:7]+".sha256")
    index.write_bytes(("\n".join(files)+"\n").encode("utf8"))
    print("index",hashlib.sha256(index.read_bytes()).hexdigest())
    return None not in totals["1.5B"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial")
    parser.add_argument("--summarize",metavar="SHA")
    parser.add_argument("--mode",choices=("search","browse"),default="search")
    parser.add_argument("--model",choices=list(d.HASHES),default="1.5B")
    parser.add_argument("--formal",action="store_true")
    args = parser.parse_args()
    if args.summarize:
        raise SystemExit(0 if summarize(args.summarize,hashlib.sha256(d.APK.read_bytes()).hexdigest()) else 1)
    if not args.serial:
        parser.error("--serial is required for device trials")
    d.ADB = ["adb","-s",args.serial]
    RAW.mkdir(exist_ok=True,parents=True)
    if not args.formal:
        RAW = RAW/"smoke"
        RAW.mkdir(exist_ok=True)
        raise SystemExit(0 if d.trial((args.mode,"MINT2"),args.model,trial) else 1)
    baseline = snapshot()
    counts = {}
    for model in ("1.5B","0.5B"):
        counts[model] = 0
        for case in CASES:
            if model!="1.5B" or case!=CASES[0]:
                time.sleep(600)
            if snapshot()!=baseline:
                raise RuntimeError("candidate changed")
            counts[model] += int(d.trial(case,model,trial))
    print(counts)
    raise SystemExit(0 if summarize(baseline[0].decode().strip(),baseline[1]) else 1)
