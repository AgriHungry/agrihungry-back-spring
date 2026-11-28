"""prepare-commit-msg 훅: 브랜치 이름의 Jira 키를 커밋 제목 앞에 붙인다. (41-2)"""

from __future__ import annotations

import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from commit_rules import add_key, branch_key  # noqa: E402

# Git이 메시지를 직접 만드는 경우(merge·squash)는 건드리지 않는다.
SKIP_SOURCES = {"merge", "squash"}


def current_branch() -> str:
    result = subprocess.run(
        ["git", "symbolic-ref", "--short", "-q", "HEAD"],
        capture_output=True,
        text=True,
        check=False,
    )
    return result.stdout.strip()  # detached HEAD면 빈 문자열


def main(argv: list[str]) -> int:
    if not argv:
        return 0
    message_file = pathlib.Path(argv[0])
    source = argv[1] if len(argv) > 1 else ""
    if source in SKIP_SOURCES:
        return 0
    key = branch_key(current_branch())
    if not key:
        return 0
    message = message_file.read_text(encoding="utf-8")
    updated = add_key(message, key)
    if updated != message:
        message_file.write_text(updated, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
