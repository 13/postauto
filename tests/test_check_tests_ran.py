import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools"))
import check_tests_ran as c


class ParseTest(unittest.TestCase):
    def test_declarations(self):
        src = """
        class FooTest {
            @Test fun plain() { }
            @Test
            fun onNextLine() { }
            @Test fun `with spaces`() = runBlocking { }
            @Test @Ignore fun ignored() { }
        }
        class BarTest {
            @Test(timeout = 5) fun withArgs() { }
        }
        """
        self.assertEqual(c.declared_tests(src), [
            ("FooTest", "plain"), ("FooTest", "onNextLine"), ("FooTest", "with spaces"),
            ("FooTest", "ignored"), ("BarTest", "withArgs")])

    def test_open_and_protected_tests_counted(self):
        src = "class A { @Test open fun a() { }\n @Test protected fun b() { } }"
        self.assertEqual(c.declared_tests(src), [("A", "a"), ("A", "b")])
        self.assertTrue(c.TEST_RE.search("@Test open fun a()"))
        self.assertTrue(c.TEST_RE.search("@Test protected fun b()"))

    def test_buildsrc_included(self):
        self.assertIn("android/buildSrc/src/test", c.SRC_DIRS)
        self.assertTrue(any("buildSrc" in g for g in c.RESULT_GLOBS))
        for d in c.SRC_DIRS:
            self.assertTrue((c.ROOT / d).is_dir(), d)

    def test_non_test_functions_ignored(self):
        self.assertEqual(c.declared_tests("class A { fun helper() {} }"), [])


if __name__ == "__main__":
    unittest.main()
