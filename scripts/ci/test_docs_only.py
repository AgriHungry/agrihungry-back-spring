"""docs_only 판정 자동 테스트. 실행: python scripts/ci/test_docs_only.py"""

from __future__ import annotations

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from docs_only import judge  # noqa: E402


class DocsOnlyTest(unittest.TestCase):
    def docs(self, *paths):
        return judge(list(paths))[0]

    def test_md_only(self):
        self.assertTrue(self.docs("README.md", "docs/db/mybatis.md"))
        self.assertTrue(self.docs(".github/pull_request_template.md"))

    def test_md_under_src_is_not_doc(self):
        self.assertFalse(self.docs("src/main/resources/ai/prompts/price-chat.v3.md"))
        self.assertFalse(self.docs("src/test/resources/ai/prompts/ai-test.v1.md"))
        self.assertFalse(self.docs("README.md", "src/main/resources/ai/prompts/price-chat.v3.md"))
        self.assertFalse(self.docs("SRC/x.md"))
        self.assertFalse(self.docs("src\\main\\resources\\x.md"))

    def test_md_and_java(self):
        self.assertFalse(self.docs("README.md", "src/main/java/A.java"))

    def test_schema_sql_is_not_doc(self):
        self.assertFalse(self.docs("docs/db/schema.sql"))
        self.assertFalse(self.docs("docs/db/schema.sql", "README.md"))

    def test_docs_images(self):
        self.assertTrue(self.docs("docs/img/a.png", "docs/img/b.JPG", "docs/c.jpeg", "docs/d.svg", "docs/e.gif"))

    def test_image_outside_docs_is_not_doc(self):
        self.assertFalse(self.docs("src/main/resources/static/a.png"))

    def test_empty_list_is_safe(self):
        self.assertFalse(judge([])[0])
        self.assertFalse(judge(["", ""])[0])

    def test_deleted_or_renamed_files(self):
        # --no-renames이므로 이름 변경은 삭제+추가 두 줄로 온다. 코드가 섞이면 문서만이 아니다.
        self.assertTrue(self.docs("docs/old.md", "docs/new.md"))
        self.assertFalse(self.docs("docs/old.md", "src/main/java/New.java"))

    def test_path_with_spaces(self):
        self.assertTrue(self.docs("docs/my notes/설계 문서.md", "docs/my notes/a b.png"))
        self.assertFalse(self.docs("docs/my notes/a b.java"))

    def test_workflow_and_pom(self):
        self.assertFalse(self.docs(".github/workflows/ci.yml"))
        self.assertFalse(self.docs("pom.xml"))
        self.assertFalse(self.docs("README.md", "pom.xml"))

    def test_test_read_files_are_not_doc(self):
        for p in (".env.example", "deploy/prod.env.example", "deploy/Caddyfile", "scripts/docs/schema-sql-header.sql"):
            self.assertFalse(self.docs(p), p)


if __name__ == "__main__":
    unittest.main()
