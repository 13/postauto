import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools"))
import check_versions as c

OK_HEAD = {"versionCode": 11, "versionName": "0.5.6", "MARKETING_VERSION": "0.5.6", "CURRENT_PROJECT_VERSION": 11}
OK_PREV = {"versionCode": 10, "versionName": "0.5.5", "MARKETING_VERSION": "0.5.5", "CURRENT_PROJECT_VERSION": 10}


class CheckTest(unittest.TestCase):
    def test_ok(self):
        self.assertEqual(c.check(OK_HEAD, OK_PREV, "v0.5.6"), [])

    def test_same_version_code(self):
        errors = c.check(dict(OK_HEAD, versionCode=10), OK_PREV, "v0.5.6")
        self.assertEqual(len(errors), 1)
        self.assertIn("versionCode", errors[0])

    def test_tag_mismatch(self):
        errors = c.check(OK_HEAD, OK_PREV, "v0.5.7")
        self.assertEqual(len(errors), 1)
        self.assertIn("tag", errors[0])

    def test_ios_marketing_mismatch(self):
        errors = c.check(dict(OK_HEAD, MARKETING_VERSION="0.5.5"), OK_PREV, "v0.5.6")
        self.assertEqual(len(errors), 1)
        self.assertIn("MARKETING_VERSION", errors[0])


class ParseTest(unittest.TestCase):
    def test_parses_real_files(self):
        root = Path(__file__).resolve().parent.parent
        v = c.parse(
            (root / "android/app/build.gradle.kts").read_text(),
            (root / "android/iosApp/project.yml").read_text(),
        )
        # The real files change with every release: check the shape and that they agree, not today's numbers.
        self.assertRegex(v["versionName"], r"^\d+\.\d+\.\d+$")
        self.assertIsInstance(v["versionCode"], int)
        self.assertGreater(v["versionCode"], 0)
        self.assertEqual(v["MARKETING_VERSION"], v["versionName"])


if __name__ == "__main__":
    unittest.main()
