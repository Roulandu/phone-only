import io
import tempfile
import unittest
from pathlib import Path
from collections import Counter
from zipfile import ZipFile

import egress as g


class GuardTests(unittest.TestCase):
    def test_known_non_connection(self):
        url = "https://goo.gle/compose-feedback"
        key = ("APK!classes.dex",url)
        self.assertFalse(g.review(Counter([key]), {key:1}))
        for altered in [("APK!new.dex",url), (key[0],url+"/other"),(key[0],url+"?test=1")]:
            self.assertTrue(g.review(Counter([altered]),{key:1}))
        self.assertTrue(g.review(Counter([key,key]),{key:1}))

    def test_reviewed_dex(self):
        url = "https://youtrack.jetbrains.com/issue/KT-55980"
        body = url.encode()
        expected = "APK!classes8-or-9.dex@" + g.hashlib.sha256(body).hexdigest()
        def scan(*entries):
            apk = io.BytesIO()
            with ZipFile(apk, "w") as z:
                for name, data in entries:
                    z.writestr(name, data)
            return g.review(Counter(g.archive(apk, "APK")), {(expected, url):1})
        for name in ("classes8.dex","classes9.dex"):
            self.assertFalse(scan((name,body)))
            self.assertTrue(scan((name,body+b" ")))
            self.assertTrue(scan((name,body+b" https://evil.invalid")))
        self.assertTrue(scan(("classes10.dex",body)))
        with self.assertRaises(ValueError):
            scan((expected[4:],body))
        self.assertTrue(scan(("classes8.dex",body), ("classes9.dex",body)))

    def test_native_comment(self):
        url = "https://android.googlesource.com/toolchain/llvm-project"
        linux = (b"\0Android (12027248, +pgo, +bolt, +lto, +mlgo, based on r522817) clang version "
                 b"18.0.1 (" + url.encode() + b" d8003a456d14a3deb8054cdaa529ffbf02d9b262)\0Linker: LLD 18.0.1\0")
        win = linux[:1] + linux[1:].replace(b", +pgo, +bolt, +lto, +mlgo",b"").split(b"Linker")[0] + linux[1:]
        for comment, count in [(linux,1),(win,2)]:
            key = (g.comment_location(comment),url)
            self.assertEqual(g.read_review()[key],count)
            self.assertTrue(g.review(Counter({key:count+1}),g.read_review()))
            self.assertNotIn((g.comment_location(comment+b"x"),url),g.read_review())
            self.assertNotIn(("APK!lib/arm64-v8a/libphone.so",url),g.read_review())

    def test_ledger(self):
        valid = dict(schemaVersion=1, defaultPolicy="deny", entries=[])
        self.assertFalse(g.ledger_errors(valid))
        self.assertTrue(g.ledger_errors(dict(valid,defaultPolicy="allow")))
        self.assertTrue(g.ledger_errors(dict(valid,entries=[dict(payloadLeavesDevice=True)])))

    def test_inventory(self):
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory)/"file"
            file.write_bytes(b"abc")
            allow = {"ok":g.sha(file)}
            self.assertFalse(g.findings({"ok":file},allow))
            self.assertTrue(g.findings({"unknown":file},allow))
            file.write_bytes(b"def")
            self.assertTrue(g.findings({"ok":file},allow))

    def test_literals(self):
        for value in ("https://evil.invalid", "https://127.0.0.1.bad/path", "192.0.2.3",
                      "evil.example", "2001:db8::4", "com/google/firebase/", "okhttp3/"):
            for enc in ("utf8","utf-16-le"):
                self.assertTrue(list(g.literals(value.encode(enc))),value)
        self.assertFalse(list(g.literals(b"http://127.0.0.1:1234/ok http://[::1]/ok")))

    def test_ipv6_boundaries(self):
        self.assertFalse(list(g.literals(b"std::bad_alloc")))
        self.assertTrue(list(g.literals(b"addr=[2001:db8::1234]")))
        self.assertTrue(list(g.literals(b"::2")))

    def test_permission(self):
        tree = "E: permission (line=1)\nDYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION\n:protectionLevel(0x01010009)=0x00000002\n:allowBackup(0x01010280)=false"
        self.assertFalse(g.permission_errors(g.PERMISSIONS,tree))
        self.assertTrue(g.permission_errors(g.PERMISSIONS|{"android.permission.INTERNET"},tree))
        self.assertTrue(g.permission_errors(g.PERMISSIONS,tree.replace("false","true")))

    def test_nested_jar(self):
        jar, aar = io.BytesIO(), io.BytesIO()
        with ZipFile(jar,"w") as z:
            z.writestr("Plugin.class","https://unlisted.invalid/api")
        with ZipFile(aar,"w") as z:
            z.writestr("classes.jar",jar.getvalue())
        self.assertEqual(list(g.archive(aar,"x")),[("x!classes.jar!Plugin.class","https://unlisted.invalid/api")])


if __name__ == "__main__":
    unittest.main()
