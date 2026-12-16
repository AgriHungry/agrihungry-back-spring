"""변경된 파일 목록이 문서만인지 판정한다(SCRUM-145).

사용: python scripts/ci/docs_only.py < 변경파일목록(줄마다 하나, `git diff --name-only -z`면 --nul)
출력: 마지막 줄 `docs_only=true|false`, 그 앞에 사유. 목록이 비면 안전 쪽(false)이다.
"""

from __future__ import annotations

import sys

IMAGE_SUFFIXES = (".png", ".jpg", ".jpeg", ".svg", ".gif")

# src/ 아래는 확장자와 상관없이 문서가 아니다. AI 프롬프트 .md(src/main/resources/ai/prompts/*.md)는 실행 중에 읽히고
# 테스트가 검사하는 운영 자원이고, src/test/resources/ai/prompts/ai-test.v1.md도 테스트 자원이라 src/ 전체를 제외한다.
TEST_READ_DOCS: frozenset[str] = frozenset()


def is_doc(path: str) -> bool:
    if path in TEST_READ_DOCS:
        return False
    lower = path.lower().replace("\\", "/")
    if lower.startswith("src/"):
        return False
    if lower.endswith(".md"):
        return True
    return lower.startswith("docs/") and lower.endswith(IMAGE_SUFFIXES)


def judge(paths: list[str]) -> tuple[bool, str]:
    paths = [p for p in paths if p]
    if not paths:
        return False, "바뀐 파일 목록이 비어 있어 전체 검사를 실행한다"
    other = [p for p in paths if not is_doc(p)]
    if other:
        return False, f"문서가 아닌 파일 {len(other)}개 포함(예: {other[0]})"
    return True, f"바뀐 {len(paths)}개가 모두 문서"


def main(argv: list[str]) -> int:
    data = sys.stdin.buffer.read().decode("utf-8", errors="replace")
    sep = "\0" if "--nul" in argv else "\n"
    paths = [p.rstrip("\r") for p in data.split(sep)]
    ok, reason = judge(paths)
    count = len([p for p in paths if p])
    print(f"changed_files={count}")
    print(f"reason={reason}")
    print(f"docs_only={'true' if ok else 'false'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
