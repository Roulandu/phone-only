"""Summarize one frozen calculator suite. Do not print UI contents or raw logs."""
import argparse
from collections import Counter
import datetime
import hashlib
import json
import math
from pathlib import Path
import re
import statistics

import calculator as c
import device as d


def require(condition, message):
    if not condition:
        raise ValueError(message)


def describe(label, values):
    if values:
        ordered = sorted(values)
        print(label, len(values), "median", round(statistics.median(values),1),
              "p90", round(ordered[math.ceil(len(values)*0.9)-1],1), "max", round(ordered[-1],1))


def report(raw, sha, apk, thermal):
    require(re.fullmatch("[0-9a-f]{40}",sha), "full candidate SHA required")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    models = ("1.5B",) if thermal else ("1.5B","0.5B")
    expected = [("1.5B","7x8")]*20 if thermal else [(m,q) for m in models for q in c.TASKS]
    rows = []
    hashes = []
    seen = set()
    last = None
    for path in sorted(raw.glob("*.json")):
        x = json.loads(path.read_bytes())
        if x["git"] != sha or (x["goal"] == "7x8") != thermal:
            continue
        model = x["model"]
        require(len(rows)<len(expected) and (model,x["goal"]) == expected[len(rows)],"duplicate or unexpected trial")
        require(x["apk"] == digest and x["weight"] == d.HASHES[model],"artifact mismatch")
        start = datetime.datetime.strptime(x["start"],"%Y%m%d-%H%M%S-%f").timestamp()
        if last is not None:
            require(start-last >= (0 if thermal else 600),"overlap or missing cooldown")
        last = x["end"]
        require(last>start and x["offline"],"timestamp or offline check")
        log = path.with_suffix(".log")
        require(log.stat().st_size>0,"empty UID log")
        for file in (path,log):
            hashes.append(hashlib.sha256(file.read_bytes()).hexdigest()+"  "+file.name)
        samples = x["samples"]
        require(samples and all(not s["sockets"] for s in samples),"UID socket evidence")
        require(all(s["thermal"] and s["battery"] for s in samples[::5]),"missing thermal evidence")
        rss = [int(re.search(r"TOTAL RSS:\s+([0-9]+)",s["memory"])[1])/1024 for s in samples if s["memory"]]
        require(rss,"no memory samples")
        r = x["result"]
        require(r["id"] not in seen,"duplicate run")
        seen.add(r["id"])
        require(r["vault"] and r["attempts"]==0 and r["tx_before"]==r["tx_after"]>=0,"storage or transmission")
        steps = r["steps"]
        require(len(steps)<=5 and [s["step"] for s in steps]==list(range(1,len(steps)+1)),"step accounting")
        if steps:
            require(r["configuration"]=="CPU/4/2048/F16/42","configuration")
        if r["status"] == "success":
            require([s["kind"] for s in steps]==["click"]*4+["submit"],"action sequence")
            require([s["outcome"] for s in steps]==["Changed"]*4+["Verified"],"unverified result")
            require([s["effect"] for s in steps[:4]]==["digit","multiply","digit","final"],"wrong effects")
            require(all(s["changed"] and s["verify_ms"]<=3000 for s in steps[:4]),"late or missing effect")
            require(max(max(rss),r["peak_kib"]/1024)<=r["limit"],"memory budget")
        x["peak"] = max(rss)
        x["duration"] = (last-start)*1000
        rows.append(x)
        print(model,x["goal"],r["status"],len(steps),"RSS MiB",round(max(rss),1),"budget",r.get("limit"))
    require(len(rows)==len(expected),"incomplete group")
    for model in models:
        group = [x for x in rows if x["model"]==model]
        trials = [x["result"] for x in group]
        steps = [s for r in trials for s in r["steps"]]
        print(model,Counter(r["status"] for r in trials),"mean steps",len(steps)/len(group))
        print("effects",Counter(s.get("error",s.get("outcome")) for s in steps))
        describe("RSS MiB",[x["peak"] for x in group])
        describe("trial_ms",[x["duration"] for x in group])
        describe("load_ms",[r["load_ms"] for r in trials if "load_ms" in r])
        for key in ("sense_ms","infer_ms","execute_ms","verify_ms","elapsed_ms"):
            describe(key,[s[key] for s in steps if key in s])
    prefix = "thermal" if thermal else "index"
    index = raw.parent/f"{prefix}-{sha[:7]}.sha256"
    index.write_bytes(("\n".join(hashes)+"\n").encode("utf8"))
    print("index SHA-256",hashlib.sha256(index.read_bytes()).hexdigest())
    return all(x["result"]["status"]=="success" for x in rows if x["model"]=="1.5B")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("sha")
    parser.add_argument("--raw",type=Path,default=None)
    parser.add_argument("--apk",type=Path,default=d.APK)
    parser.add_argument("--thermal",action="store_true")
    args = parser.parse_args()
    directory = args.raw or (c.RAW/"thermal" if args.thermal else c.RAW)
    raise SystemExit(0 if report(directory,args.sha,args.apk,args.thermal) else 1)
