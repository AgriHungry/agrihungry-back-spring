"""커밋 훅 규칙 자동 테스트. 실행: python scripts/hooks/test_hooks.py"""

from __future__ import annotations

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from commit_rules import add_key, branch_key, validate  # noqa: E402


class BranchKeyTest(unittest.TestCase):
    def test_extracts_key(self):
        self.assertEqual(branch_key("feat/SCRUM-12-user-login"), "SCRUM-12")
        self.assertEqual(branch_key("hotfix/SCRUM-45-login-error"), "SCRUM-45")
        self.assertEqual(branch_key("chore/SCRUM-16"), "SCRUM-16")

    def test_no_key(self):
        self.assertIsNone(branch_key("chore/init-repo"))
        self.assertIsNone(branch_key("dev"))
        self.assertIsNone(branch_key("main"))
        self.assertIsNone(branch_key(""))


class AddKeyTest(unittest.TestCase):
    def test_prefixes_subject(self):
        self.assertEqual(add_key("feat: add login\n", "SCRUM-1"), "[SCRUM-1] feat: add login\n")

    def test_prefixes_any_type(self):
        self.assertEqual(add_key("chore: tidy\n", "SCRUM-1"), "[SCRUM-1] chore: tidy\n")

    def test_no_duplicate_key(self):
        message = "[SCRUM-1] feat: add login\n"
        self.assertEqual(add_key(message, "SCRUM-1"), message)

    def test_keeps_body_and_comments(self):
        message = "# comment\nfix: handle error\n\nbody\n"
        self.assertEqual(add_key(message, "SCRUM-24"), "# comment\n[SCRUM-24] fix: handle error\n\nbody\n")

    def test_skips_merge_and_revert(self):
        for message in ("Merge branch 'main' into dev\n", 'Revert "feat: x"\n'):
            self.assertEqual(add_key(message, "SCRUM-1"), message)

    def test_without_branch_key(self):
        self.assertEqual(add_key("chore: set up\n", None), "chore: set up\n")

    def test_empty_message(self):
        self.assertEqual(add_key("\n# only comments\n", "SCRUM-1"), "\n# only comments\n")


class ValidateTest(unittest.TestCase):
    def test_valid_messages(self):
        for message in (
            "[SCRUM-12] feat: add login api",
            "[SCRUM-24] fix: handle login error",
            "[SCRUM-3] refactor: extract service",
            "chore: set up repository",
            "ci: add backend workflow",
            "docs: update readme",
            "build: bump spring boot",
            "[SCRUM-16] chore: add spotless",
        ):
            self.assertIsNone(validate(message + "\n"), message)

    def test_key_required(self):
        for message in ("feat: add login", "fix: bug", "refactor: tidy"):
            self.assertIsNotNone(validate(message), message)

    def test_invalid_format(self):
        for message in ("add login", "feat add login", "Feat: add", "feature: add", "feat:add", "[SCRUM-1]feat: x"):
            self.assertIsNotNone(validate(message), message)

    def test_skipped_messages(self):
        for message in (
            "Merge branch 'main' into dev",
            "Merge pull request #3 from x",
            'Revert "[SCRUM-1] feat: add login"',
            "fixup! [SCRUM-1] feat: add login",
        ):
            self.assertIsNone(validate(message), message)

    def test_ignores_comment_lines(self):
        self.assertIsNone(validate("# Please enter the commit message\nchore: tidy\n"))

    def test_empty(self):
        self.assertIsNotNone(validate("# only comment\n\n"))


if __name__ == "__main__":
    unittest.main()
