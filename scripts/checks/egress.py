"""M1 artifact guard. Only the host build uses Python. No network access."""
import hashlib
import io
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import struct
import zipfile
from collections import Counter

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).parent
APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
PERMISSIONS = {
    "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.POST_NOTIFICATIONS", "android.permission.WAKE_LOCK",
    "com.phoneonly.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
}
URL = re.compile(rb"(?i)(?:https?|wss?|ftp)://[a-z0-9._:/?#@%&=+~\[\]-]+")
IP = re.compile(rb"(?<![0-9.])(?:\d{1,3}\.){3}\d{1,3}(?![0-9.])")
HOST = re.compile(rb"(?i)(?<![a-z0-9._-])(?:[a-z0-9-]+\.)+(?:com|net|org|io|dev|cn|cloud|ai|app|xyz|co|me|info|example|test|invalid)(?![a-z0-9._-])(?:[/:?#][a-z0-9._:/?#@%&=+~\[\]-]*)?")
DENIED = re.compile(rb"(?i)okhttp3[/.:]|retrofit2[/.:]|com[/\.]google[/\.]firebase[/\.]|com[/\.]amazonaws[/\.]|io[/\.]sentry[/\.]|com[/\.]umeng[/\.]|com[/\.]google[/\.]android[/\.]gms[/\.]ads[/\.]")
LOOP = re.compile(r"(?i)^[a-z]+://(?:127\.0\.0\.1|\[::1\])(?::\d+)?(?:[/?#]|$)")


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def dex_text(data):
    # Scan the string index, not encoded line tables that happen to resemble IPv6.
    count, offset = struct.unpack_from("<II",data,56)
    values = []
    for i in range(count):
        pos, = struct.unpack_from("<I",data,offset + 4*i)
        while data[pos] >= 128:
            pos += 1
        values.append(data[pos+1:data.index(0,pos+1)])
    return b"\n".join(values)


def resource_text(data, pos=0):
    kind, header, size = struct.unpack_from("<HHI",data,pos)
    if size < header or header < 8 or pos+size > len(data):
        raise ValueError("bad resource chunk")
    if kind == 1:
        n, _, flags, start = struct.unpack_from("<IIII",data,pos+8)
        for i in range(n):
            delta, = struct.unpack_from("<I",data,pos+header+i*4)
            p = pos+start+delta
            if flags & 256:
                p += 2 if data[p] & 128 else 1
                p += 2 if data[p] & 128 else 1
                yield data[p:data.index(0,p)]
            else:
                length, = struct.unpack_from("<H",data,p)
                p += 2
                if length & 32768:
                    length = ((length & 32767)<<16) | struct.unpack_from("<H",data,p)[0]
                    p += 2
                yield data[p:p+length*2].decode("utf-16-le",errors="replace").encode()
    if kind in (2,512):
        p = pos+header
        while p < pos+size:
            yield from resource_text(data,p)
            p += struct.unpack_from("<I",data,p+4)[0]


def strings(data):
    if data.startswith(b"dex\n"):
        yield dex_text(data)
        return
    yield data
    if data.count(b'\x00') > 4:
        for item in re.findall(rb'(?:[\x20-\x7e]\x00){6,}', data):
            yield item[::2]


def literals(data):
    for raw in strings(data):
        for url in URL.findall(raw):
            if not LOOP.match(url.decode()):
                yield url.decode()
        rest = URL.sub(b' ', raw)
        if b"::" in rest or rest.count(b":") >= 7:
            for address in re.findall(rb"(?:^|[\x00\s\[\x22'=,])((?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4})(?=$|[\x00\s\]\x22',/])",rest):
                if len(address) < 3:
                    continue
                try:
                    ip6 = ipaddress.IPv6Address(address.decode())
                except ValueError:
                    continue
                if str(ip6) != "::1":
                    yield address.decode()
        for value in IP.findall(rest) if b"." in rest else ():
            try:
                ip = ipaddress.ip_address(value.decode())
            except ValueError:
                continue
            if str(ip) != "127.0.0.1":
                yield str(ip)
        for host in HOST.findall(rest) if b"." in rest else ():
            yield host.decode()
        if DENIED.search(raw):
            yield "blocked SDK"


def archive(source, origin, depth=0):
    if depth > 4:
        raise ValueError("archive nesting limit")
    with zipfile.ZipFile(source) as z:
        for entry in z.infolist():
            name = entry.filename
            data = z.read(entry)
            if name == "resources.arsc":
                data = b"\n".join(resource_text(data))
            location = origin + "!" + name
            # D8 moves this dependency between incremental and clean builds.
            # Aggregate both slots so duplicate copies still exceed the reviewed counts.
            if location in ("APK!classes8.dex", "APK!classes9.dex"):
                location = "APK!classes8-or-9.dex@" + hashlib.sha256(data).hexdigest()
            elif location.startswith("APK!classes8-or-9.dex@"):
                raise ValueError("reserved DEX review key")
            if location == "APK!lib/arm64-v8a/libphone.so":
                start, end = native_comment(data)
                section = data[start:end]
                for literal in literals(section):
                    yield comment_location(section), literal
                data = data[:start] + b"\0" + data[end:]
            if name.lower().endswith((".jar", ".aar", ".apk", ".zip")):
                yield from archive(io.BytesIO(data), location, depth+1)
            else:
                for literal in literals(data):
                    yield location, literal


def permission_errors(perms, tree):
    errors = sorted(perms ^ PERMISSIONS)
    if not re.search(r":allowBackup\([^)]+\)=false", tree):
        errors.append("backup")
    if not re.search(r'E: permission [^\n]*\n[^\n]*DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION[^\n]*\n[^\n]*:protectionLevel\([^)]+\)=0x00000002', tree):
        errors.append("receiver signature")
    return errors


def ledger_errors(ledger):
    if ledger != {"schemaVersion": 1, "defaultPolicy": "deny", "entries": []}:
        return ["M1 side-load only: require deny and empty entries"]
    return []


def inventory():
    table = ROOT / "app/build/reports/runtime.tsv"
    allowed = dict(line.split() for line in (HERE / "runtime-allow.txt").read_text().splitlines())
    actual = {}
    for line in table.read_text(encoding="utf8").splitlines():
        coord, file = line.split("\t")
        path = Path(file)
        if coord in actual and path != actual[coord]:
            raise ValueError("ambiguous " + coord)
        actual[coord] = path
    if not actual:
        raise ValueError("empty runtime classpath")
    return actual, allowed


def findings(actual, allowed):
    return [coord for coord, path in actual.items()
            if DENIED.search(coord.encode()) or allowed.get(coord) != sha(path)]


def review(hits, reviewed):
    return [f"{name} {item} ({count})" for (name,item),count in hits.items()
            if reviewed.get((name,item)) != count or item == "blocked SDK"]


def read_review():
    reviewed = {}
    for row in (HERE/"reviewed-text.tsv").read_text(encoding="utf8").splitlines():
        location, literal, count, reason = row.split("\t")
        if not reason.strip() or not literal or "*" in literal or literal == "blocked SDK":
            raise ValueError("invalid review")
        reviewed[location,literal] = int(count)
    return reviewed


def comment_location(section):
    return "APK!lib/arm64-v8a/libphone.so!.comment@" + hashlib.sha256(section).hexdigest()


def native_comment(data):
    # ELF64 little-endian. Accept only the non-allocated compiler metadata section.
    if data[:6] != b"\x7fELF\x02\x01":
        raise ValueError("unexpected ELF")
    base, = struct.unpack_from("<Q", data, 40)
    step, count, index = struct.unpack_from("<HHH", data, 58)
    names, = struct.unpack_from("<Q", data, base + index*step + 24)
    for i in range(count):
        entry = base + i*step
        offset, kind, flags = struct.unpack_from("<IIQ", data, entry)
        if data[names+offset:names+offset+9] == b".comment\0" and kind == 1 and not flags & 2:
            start, length = struct.unpack_from("<QQ", data, entry+24)
            if length and start+length <= len(data):
                return start, start+length
    raise ValueError("missing compiler metadata")


def main():
    out = ROOT / "reports"
    out.mkdir(exist_ok=True)
    sdk = Path(os.environ["ANDROID_HOME"])
    tool = sdk / "build-tools/35.0.0" / ("aapt2.exe" if os.name == "nt" else "aapt2")
    def dump(kind, *args):
        return subprocess.check_output([str(tool),"dump",kind,str(APK),*args],encoding="utf8")
    perms = set(re.findall(r"uses-permission[^:]*: name='([^']+)'",dump("permissions")))
    errors = permission_errors(perms, dump("xmltree","--file","AndroidManifest.xml"))
    errors += ledger_errors(json.loads((ROOT/"egress-ledger.json").read_text()))
    actual, allowed = inventory()
    errors += findings(actual, allowed)
    hits = Counter(archive(APK,"APK"))
    for coord,path in actual.items():
        hits.update(archive(path,coord))
    reviewed = read_review()
    errors += review(hits,reviewed)
    report = dict(apkSha256=sha(APK), permissions=sorted(perms), dependencies=sorted(actual),
                  literals=[[*key,n] for key,n in sorted(hits.items())], violations=errors)
    (out/"egress.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n",encoding="utf8")
    print(json.dumps(dict(checked=len(actual)+len(hits)+len(perms)+1,errors=errors)))


if __name__ == "__main__":
    main()
