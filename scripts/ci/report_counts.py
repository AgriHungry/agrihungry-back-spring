"""surefire 리포트의 클래스별 테스트 건수를 모으고 합친다(SCRUM-147). 표준 라이브러리만 쓴다.

  collect   --reports target/surefire-reports --out counts.txt
            TEST-*.xml을 읽어 바깥 클래스(`$Nested`는 합산)별로 `클래스 실행 실패 오류 건너뜀` 한 줄씩 쓴다. 표준 출력에 요약을 낸다.
  aggregate --counts-dir DIR --expected expected.txt [--optional optional.txt]
            DIR 아래 모든 counts 파일을 합친다. expected(한 줄에 클래스 하나)에 있는데 기록이 없는 클래스는 이름을 출력하고 1로 끝난다.
            optional(테스트가 없을 것 같은 클래스)에 든 클래스는 기록이 없어도 실패로 보지 않는다.
            기록이 없다는 것은 그 클래스에서 테스트가 하나도 실행되지 않았다는 뜻이라(surefire는 테스트가 없는 클래스의 리포트를 만들지 않는다)
            조용히 빠진 테스트를 놓치지 않으려고 실패로 처리한다.
"""

from __future__ import annotations

import argparse
import pathlib
import sys
import xml.etree.ElementTree as ET


def _outer(name: str) -> str:
    return name.split("$", 1)[0]


def collect(reports: pathlib.Path) -> dict[str, list[int]]:
    result: dict[str, list[int]] = {}
    for xml in sorted(reports.glob("TEST-*.xml")):
        root = ET.parse(xml).getroot()
        suites = [root] if root.tag == "testsuite" else root.iter("testsuite")
        for suite in suites:
            name = suite.get("name")
            if not name:
                continue
            row = result.setdefault(_outer(name), [0, 0, 0, 0])
            for k, attr in enumerate(("tests", "failures", "errors", "skipped")):
                row[k] += int(suite.get(attr) or 0)
    return result


def read_counts(path: pathlib.Path) -> dict[str, list[int]]:
    result: dict[str, list[int]] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if len(parts) != 5:
            continue
        row = result.setdefault(parts[0], [0, 0, 0, 0])
        for k in range(4):
            row[k] += int(parts[k + 1])
    return result


def cmd_collect(args: argparse.Namespace) -> int:
    counts = collect(args.reports)
    args.out.write_text("".join(f"{c} {' '.join(map(str, r))}\n" for c, r in sorted(counts.items())), encoding="utf-8")
    tests = sum(r[0] for r in counts.values())
    print(f"classes={len(counts)}")
    print(f"tests={tests}")
    print(f"skipped={sum(r[3] for r in counts.values())}")
    return 0


def cmd_aggregate(args: argparse.Namespace) -> int:
    expected = [c for c in args.expected.read_text(encoding="utf-8").split() if c]
    merged: dict[str, list[int]] = {}
    files = sorted(args.counts_dir.rglob("*.txt"))
    for f in files:
        for c, r in read_counts(f).items():
            row = merged.setdefault(c, [0, 0, 0, 0])
            for k in range(4):
                row[k] += r[k]
    optional = set(args.optional.read_text(encoding="utf-8").split()) if args.optional else set()
    missing = [c for c in expected if c not in merged and c not in optional]
    skipped_ok = [c for c in expected if c not in merged and c in optional]
    unexpected = sorted(c for c in merged if c not in set(expected))
    tests = sum(r[0] for r in merged.values())
    skipped = sum(r[3] for r in merged.values())
    print(f"묶음에 넣은 클래스 {len(expected)}개, 실행 기록이 있는 클래스 {len(merged)}개, 테스트 {tests}건(건너뜀 {skipped}건), 기록 파일 {len(files)}개")
    if skipped_ok:
        print(f"실행 기록이 없지만 테스트가 없을 것 같은 클래스 {len(skipped_ok)}개(실패로 보지 않음): {', '.join(skipped_ok)}")
    if unexpected:
        print(f"묶음 목록에 없는데 실행된 클래스 {len(unexpected)}개: {', '.join(unexpected)}")
    if missing:
        print(f"실행 기록이 없는 클래스 {len(missing)}개(테스트가 하나도 실행되지 않았다): {', '.join(missing)}")
        return 1
    if not expected or tests == 0:
        print("테스트가 한 건도 집계되지 않았다")
        return 1
    return 0


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("collect")
    c.add_argument("--reports", type=pathlib.Path, default=pathlib.Path("target/surefire-reports"))
    c.add_argument("--out", type=pathlib.Path, required=True)
    c.set_defaults(func=cmd_collect)
    a = sub.add_parser("aggregate")
    a.add_argument("--counts-dir", type=pathlib.Path, required=True)
    a.add_argument("--expected", type=pathlib.Path, required=True)
    a.add_argument("--optional", type=pathlib.Path, help="실행 기록이 없어도 되는 클래스 목록(한 줄에 하나)")
    a.set_defaults(func=cmd_aggregate)
    args = ap.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
