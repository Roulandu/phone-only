"""Continuous thermal observation only. Does not measure discharge under USB power."""
import argparse
import hashlib
import subprocess
import calculator as c
import device as d


def observe(goal, model, uid, digest):
    for i in range(20):
        if int(d.shell("dumpsys thermalservice | grep 'Thermal Status:'").split()[-1]) >= 2:
            raise RuntimeError("stop at moderate thermal status")
        if int(d.shell("dumpsys battery | grep temperature").split()[-1]) >= 400:
            raise RuntimeError("battery temperature stop")
        if not c.run(goal,model,uid,digest):
            raise RuntimeError("thermal observation interrupted")
        if i % 4 == 3:
            print("20-step blocks finished:",(i+1)//4,flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial",required=True)
    args = parser.parse_args()
    d.ADB = ["adb","-s",args.serial]
    if subprocess.check_output(["git","status","--porcelain"],cwd=d.ROOT).strip():
        raise RuntimeError("commit the candidate first")
    c.RAW = c.RAW / "thermal"
    c.RAW.mkdir(exist_ok=True,parents=True)
    print("APK",hashlib.sha256(d.APK.read_bytes()).hexdigest(),flush=True)
    d.trial("7x8","1.5B",observe)
