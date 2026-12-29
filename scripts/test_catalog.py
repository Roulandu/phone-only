import unittest
import catalog


class CatalogEvidenceTest(unittest.TestCase):
    def sample(self, kinds):
        return dict(status="success",configuration="CPU/4/2048/F16/42",peak_kib=100,limit=1000,
                    steps=[dict(step=i+1,kind=k,outcome="Verified" if k=="submit" else "Changed",
                                execute_ms=1500,verify_ms=100) for i,k in enumerate(kinds)])

    def test_both_layouts_and_retry(self):
        self.assertTrue(catalog.score("search",self.sample(["type","click","back","submit"])))
        run = self.sample(["swipe","swipe","click","wait","submit"])
        run["steps"][0]["outcome"]="Retry"
        self.assertTrue(catalog.score("browse",run))

    def test_wrong_group_is_replanned_before_dispatch(self):
        run = self.sample(["type","type","click","back","submit"])
        first = run["steps"][0]
        first.update(outcome="Retry",error="choice_mismatch")
        with self.assertRaises(RuntimeError):
            catalog.score("search",run)
        del first["execute_ms"]
        del first["verify_ms"]
        self.assertTrue(catalog.score("search",run))

    def test_rejects_forged_success(self):
        for kinds in (["submit"], ["type","click","submit"], ["swipe","click","wait","submit"],
                      ["type","click","back","submit","submit","submit"]):
            with self.assertRaises(RuntimeError):
                catalog.score("search",self.sample(kinds))
        for patch in (dict(verify_ms=3001),dict(passive=True),dict(step=1)):
            run = self.sample(["swipe","click","wait","submit"])
            run["steps"][2].update(patch)
            with self.assertRaises(RuntimeError):
                catalog.score("browse",run)


if __name__ == "__main__":
    unittest.main()
