"""커밋 메시지 규칙(41-2 커밋·PR 규칙)을 한곳에 모은 모듈.

- 형식: ``[SCRUM-123] type: English description`` 또는 ``type: English description``
- feat·fix·refactor 커밋은 Jira 키가 필수다.
- Git 기본 Merge·Revert 메시지와 fixup!/squash!/amend! 커밋은 검사하지 않는다.
"""

from __future__ import annotations

import re

TYPES = ("feat", "fix", "refactor", "test", "docs", "style", "build", "ci", "chore")
KEY_REQUIRED_TYPES = ("feat", "fix", "refactor")

KEY_PATTERN = re.compile(r"SCRUM-\d+")
BRANCH_KEY_PATTERN = re.compile(r"^[a-z]+/(SCRUM-\d+)(?:-|$)")
SUBJECT_PATTERN = re.compile(
    r"^(?:\[(?P<key>SCRUM-\d+)\] )?(?P<type>[a-z]+): (?P<desc>\S.*)$"
)
SKIP_PREFIXES = ("Merge ", 'Revert "', "fixup! ", "squash! ", "amend! ")


def branch_key(branch: str) -> str | None:
    """브랜치 이름에서 Jira 키를 꺼낸다. 예: feat/SCRUM-12-user-login -> SCRUM-12"""
    match = BRANCH_KEY_PATTERN.match(branch.strip())
    return match.group(1) if match else None


def subject_of(message: str) -> str:
    """주석(#)과 빈 줄을 제외한 첫 줄을 제목으로 본다."""
    for line in message.splitlines():
        if line.startswith("#"):
            continue
        if line.strip():
            return line.rstrip()
    return ""


def is_skipped(subject: str) -> bool:
    return subject.startswith(SKIP_PREFIXES)


def add_key(message: str, key: str | None) -> str:
    """prepare-commit-msg: 브랜치 키가 있고 제목에 키가 없으면 제목 앞에 붙인다."""
    if not key:
        return message
    subject = subject_of(message)
    if not subject or is_skipped(subject) or KEY_PATTERN.search(subject):
        return message
    lines = message.splitlines(keepends=True)
    for index, line in enumerate(lines):
        if line.rstrip() == subject:
            lines[index] = f"[{key}] {line}"
            break
    return "".join(lines)


def validate(message: str) -> str | None:
    """commit-msg: 규칙 위반이면 오류 메시지를, 통과하면 None을 돌려준다."""
    subject = subject_of(message)
    if not subject:
        return "커밋 메시지가 비어 있습니다."
    if is_skipped(subject):
        return None
    match = SUBJECT_PATTERN.match(subject)
    if not match:
        return (
            "커밋 제목 형식이 올바르지 않습니다.\n"
            "  형식: [SCRUM-123] type: English description  또는  type: English description\n"
            f"  입력: {subject}"
        )
    commit_type = match.group("type")
    if commit_type not in TYPES:
        return f"알 수 없는 타입 '{commit_type}'. 허용: {', '.join(TYPES)}"
    if commit_type in KEY_REQUIRED_TYPES and not match.group("key"):
        return (
            f"'{commit_type}' 커밋은 Jira 키가 필요합니다. "
            "feat/SCRUM-12-... 형식 브랜치에서 커밋하거나 제목에 [SCRUM-12]를 붙이세요."
        )
    return None
