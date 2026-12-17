"""test_shards.py·report_counts.py 자동 테스트. 실행: python scripts/ci/test_test_shards.py"""

from __future__ import annotations

import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

import report_counts  # noqa: E402
import test_shards  # noqa: E402


def write(root: pathlib.Path, rel: str, body: str = "class X { @Test void t() {} }") -> None:
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(body, encoding="utf-8")


def sample_tree(root: pathlib.Path, n: int) -> list[str]:
    names = []
    for i in range(n):
        name = f"p{i % 3}.C{i:02d}Test"
        write(root, name.replace(".", "/") + ".java", f"class C{i:02d}Test {{ @Test void t() {{}} }}")
        names.append(name)
    return sorted(names)


class FindClassesTest(unittest.TestCase):
    def test_name_rules_and_exclusions(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            write(root, "a/FooTest.java", "class FooTest { @Test void t() {} }")
            write(root, "a/FooTests.java", "class FooTests { @Test void t() {} }")
            write(root, "a/TestFoo.java", "class TestFoo { @Test void t() {} }")
            write(root, "a/FooTestCase.java", "class FooTestCase { @Test void t() {} }")
            write(root, "a/FooIT.java", "class FooIT { @Test void t() {} }")  # 기본 규칙에 없다
            write(root, "a/Helper.java", "class Helper { @Test void t() {} }")
            write(root, "a/AbstractBaseTest.java", "abstract class AbstractBaseTest { @Test void t() {} }")
            write(root, "a/TestImages.java", "final class TestImages { }")
            write(root, "a/SubTest.java", "class SubTest extends AbstractBaseTest { }")
            write(root, "a/OnlyNestedTest.java", "class OnlyNestedTest { @Nested class In { @Test void t() {} } }")
            write(root, "a/TestFilter.java", "final class TestFilter extends TypeExcludeFilter { }")
            # 이름 규칙에 맞으면 추상 클래스·테스트 없는 클래스도 전부 묶음에 넣는다
            self.assertEqual(
                test_shards.find_classes(root),
                [
                    "a.AbstractBaseTest",
                    "a.FooTest",
                    "a.FooTestCase",
                    "a.FooTests",
                    "a.OnlyNestedTest",
                    "a.SubTest",
                    "a.TestFilter",
                    "a.TestFoo",
                    "a.TestImages",
                ],
            )
            # 테스트가 없을 것 같은 클래스는 집계에서 기록이 없어도 되는 쪽으로만 가려낸다
            self.assertEqual(
                test_shards.find_optional_classes(root),
                ["a.AbstractBaseTest", "a.TestFilter", "a.TestImages"],
            )

    def test_wrong_guess_never_drops_a_class(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            write(root, "a/ComposedTest.java", "class ComposedTest { @MyIntegrationTest void t() {} }")  # 합성 애너테이션
            write(root, "a/DefaultMethodTest.java", "class DefaultMethodTest implements Shared { }")  # 인터페이스 기본 메서드
            self.assertEqual(test_shards.find_classes(root), ["a.ComposedTest", "a.DefaultMethodTest"])
            self.assertEqual(test_shards.find_optional_classes(root), ["a.ComposedTest", "a.DefaultMethodTest"])
            rc = test_shards.main(["--shards", "1", "--index", "1", "--test-dir", str(root), "--durations", str(root / "x")])
            self.assertEqual(rc, 0)

    def test_matches_real_repository(self):
        found = test_shards.find_classes()
        self.assertGreater(len(found), 100)
        self.assertEqual(len(found), len(set(found)))
        self.assertTrue(set(test_shards.find_optional_classes()) <= set(found))


class SplitTest(unittest.TestCase):
    def test_every_class_exactly_once(self):
        with tempfile.TemporaryDirectory() as d:
            classes = sample_tree(pathlib.Path(d), 37)
        durations = {c: float(i % 7) for i, c in enumerate(classes)}
        for n in (1, 2, 5, 10, 37, 50):
            bins = test_shards.split(classes, durations, n)
            self.assertEqual(len(bins), n)
            flat = [c for b in bins for c in b]
            self.assertEqual(sorted(flat), classes, n)

    def test_deterministic(self):
        classes = [f"p.C{i:02d}Test" for i in range(30)]
        durations = {c: float((i * 7) % 11) for i, c in enumerate(classes)}
        a = test_shards.split(classes, durations, 4)
        b = test_shards.split(list(reversed(classes)), dict(reversed(list(durations.items()))), 4)
        self.assertEqual(a, b)

    def test_new_class_included_and_missing_ignored(self):
        classes = ["p.ATest", "p.BTest", "p.NewTest"]
        durations = {"p.ATest": 10.0, "p.BTest": 1.0, "p.GoneTest": 99.0}
        bins = test_shards.split(classes, durations, 2)
        self.assertEqual(sorted(c for b in bins for c in b), classes)
        self.assertNotIn("p.GoneTest", [c for b in bins for c in b])

    def test_more_shards_than_classes_gives_empty_bins(self):
        bins = test_shards.split(["p.ATest", "p.BTest"], {}, 5)
        self.assertEqual(sum(1 for b in bins if not b), 3)

    def test_balance(self):
        classes = [f"p.C{i:02d}Test" for i in range(60)]
        durations = {c: float(1 + (i * 13) % 40) for i, c in enumerate(classes)}
        bins = test_shards.split(classes, durations, 6)
        sums = [sum(durations[c] for c in b) for b in bins]
        self.assertLessEqual(max(sums) - min(sums), max(durations.values()))
        self.assertLessEqual(max(sums), sum(durations.values()) / 6 + max(durations.values()))

    def test_one_huge_class_gets_own_bin(self):
        classes = ["p.HugeTest"] + [f"p.S{i}Test" for i in range(6)]
        durations = {"p.HugeTest": 100.0, **{f"p.S{i}Test": 1.0 for i in range(6)}}
        bins = test_shards.split(classes, durations, 3)
        self.assertEqual([b for b in bins if "p.HugeTest" in b], [["p.HugeTest"]])


class DurationsTest(unittest.TestCase):
    def test_comments_blank_and_bad_lines_ignored(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "dur.txt"
            f.write_text("# 주석\n\np.ATest 1.5\nbad line here\np.BTest x\np.CTest 2\n", encoding="utf-8")
            self.assertEqual(test_shards.load_durations(f), {"p.ATest": 1.5, "p.CTest": 2.0})
            self.assertEqual(test_shards.load_durations(pathlib.Path(d) / "none.txt"), {})

    def test_real_file_parses(self):
        self.assertGreater(len(test_shards.load_durations()), 100)


class CliTest(unittest.TestCase):
    def run_cli(self, *argv):
        import contextlib
        import io

        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            rc = test_shards.main(list(argv))
        return rc, buf.getvalue()

    def test_index_output_and_empty_shard(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            classes = sample_tree(root, 2)
            seen = []
            for i in range(1, 4):
                rc, out = self.run_cli("--shards", "3", "--index", str(i), "--test-dir", str(root), "--durations", str(root / "x"))
                self.assertEqual(rc, 0)
                line = out.strip()
                seen += line.split(",") if line else []
            self.assertEqual(sorted(seen), classes)
            rc, out = self.run_cli("--shards", "3", "--index", "3", "--test-dir", str(root), "--durations", str(root / "x"))
            self.assertEqual(out, "\n")

    def test_summary(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            sample_tree(root, 4)
            rc, out = self.run_cli("--shards", "2", "--summary", "--test-dir", str(root), "--durations", str(root / "x"))
            self.assertEqual(rc, 0)
            self.assertIn("shard 1: 클래스 2개", out)
            self.assertIn("합계: 묶음에 들어간 클래스 4개", out)
            self.assertIn("실행 기록이 없어도 되는 클래스 0개", out)


class ReportCountsTest(unittest.TestCase):
    XML = (
        '<?xml version="1.0"?><testsuite name="{n}" tests="{t}" failures="0" errors="0" skipped="{s}"></testsuite>'
    )

    def test_collect_merges_nested_and_aggregate_detects_missing(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            rep = root / "reports"
            rep.mkdir()
            (rep / "TEST-p.ATest.xml").write_text(self.XML.format(n="p.ATest", t=2, s=0), encoding="utf-8")
            (rep / "TEST-p.ATest$In.xml").write_text(self.XML.format(n="p.ATest$In", t=3, s=1), encoding="utf-8")
            counts = report_counts.collect(rep)
            self.assertEqual(counts, {"p.ATest": [5, 0, 0, 1]})
            out = root / "counts" / "s1.txt"
            out.parent.mkdir()
            self.assertEqual(report_counts.main(["collect", "--reports", str(rep), "--out", str(out)]), 0)
            exp = root / "expected.txt"
            exp.write_text("p.ATest\n", encoding="utf-8")
            self.assertEqual(report_counts.main(["aggregate", "--counts-dir", str(out.parent), "--expected", str(exp)]), 0)
            exp.write_text("p.ATest\np.BTest\n", encoding="utf-8")
            self.assertEqual(report_counts.main(["aggregate", "--counts-dir", str(out.parent), "--expected", str(exp)]), 1)
            opt = root / "optional.txt"
            opt.write_text("p.BTest\n", encoding="utf-8")
            args = ["aggregate", "--counts-dir", str(out.parent), "--expected", str(exp), "--optional", str(opt)]
            self.assertEqual(report_counts.main(args), 0)
            exp.write_text("p.ATest\np.BTest\np.CTest\n", encoding="utf-8")
            self.assertEqual(report_counts.main(args), 1)


if __name__ == "__main__":
    unittest.main()
