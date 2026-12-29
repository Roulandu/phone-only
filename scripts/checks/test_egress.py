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
