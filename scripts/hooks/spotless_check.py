"""pre-commit 훅: Maven Wrapper로 전체 Java 포맷을 검사한다. (41-4)

OS에 맞는 Wrapper(mvnw / mvnw.cmd)를 골라 실행한다. 실패하면 ``spotless:apply``로 정리한 뒤
변경 내용을 확인하고 다시 스테이징한다.
"""

from __future__ import annotations

import os
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]


def main() -> int:
    wrapper = ROOT / ("mvnw.cmd" if os.name == "nt" else "mvnw")
    command = [str(wrapper), "-q", "spotless:check"]
    result = subprocess.run(command, cwd=ROOT, check=False, shell=(os.name == "nt"))
    if result.returncode != 0:
        fix = "mvnw.cmd spotless:apply" if os.name == "nt" else "./mvnw spotless:apply"
        print(
            f"[spotless] 포맷 검사 실패. '{fix}' 실행 후 git diff로 확인하고 다시 스테이징하세요.",
            file=sys.stderr,
        )
    return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
