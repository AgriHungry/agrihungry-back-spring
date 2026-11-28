"""commit-msg 훅: 커밋 메시지 형식과 Jira 키 규칙을 검사한다. (41-2)"""

from __future__ import annotations

import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from commit_rules import validate  # noqa: E402


def main(argv: list[str]) -> int:
    if not argv:
        return 0
    message = pathlib.Path(argv[0]).read_text(encoding="utf-8")
    error = validate(message)
    if error:
        print(f"[commit-msg] {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
