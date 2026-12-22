"""테스트 클래스를 N개 묶음(shard)으로 나눈다(SCRUM-147). 표준 라이브러리만 쓴다.

사용:
  python scripts/ci/test_shards.py --shards 14 --index 3      # 3번 묶음의 클래스를 쉼표로 이은 한 줄(-Dtest 값). 비면 빈 줄
  python scripts/ci/test_shards.py --shards 14 --summary      # 묶음별 클래스 수·예상 초, 실행 기록이 없어도 되는 클래스
  python scripts/ci/test_shards.py --list                     # 묶음에 들어가는 클래스 전체(한 줄에 하나)
  python scripts/ci/test_shards.py --list-optional            # 그중 실행 기록이 없어도 집계가 실패하지 않는 클래스

대상: src/test/java 아래에서 surefire 기본 포함 규칙(Test*, *Test, *Tests, *TestCase)에 맞는 파일 이름의 클래스는 전부 묶음에 넣는다.
추상 클래스·테스트 없는 클래스도 넣는다(surefire가 알아서 건너뛴다). 테스트가 없을 것 같다는 판정(_has_tests)은 집계 검사에서
"실행 기록이 없어도 되는 클래스"를 가리는 데만 쓴다. 판정이 틀려도 테스트가 빠지지 않고, 최악의 경우 집계가 실패해 눈에 띈다. 가중치는 scripts/ci/test-durations.txt(없는 클래스는 기본값).
분배: 무거운 순(동률은 이름순)으로 지금까지 합이 가장 작은 묶음(동률은 번호순)에 넣는다. 같은 입력이면 결과가 항상 같다.
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
DEFAULT_TEST_DIR = ROOT / "src" / "test" / "java"
DEFAULT_DURATIONS = pathlib.Path(__file__).resolve().parent / "test-durations.txt"
DEFAULT_SECONDS = 5.0

_NAME = re.compile(r"^(Test.*|.*Test|.*Tests|.*TestCase)$")
_TEST_MARK = re.compile(r"@(Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate|Nested)\b")


def _has_tests(path: pathlib.Path, stems: set[str]) -> bool:
    """이름이 규칙에 맞는 파일 중 테스트를 담을 수 있는 것만 남긴다.

    추상 클래스는 surefire가 실행하지 않는다. 테스트 애너테이션이 없으면(예: TestImages, TestClassExclusion) 같은 테스트 폴더의
    클래스를 상속할 때만 남긴다(상속으로 테스트를 갖는 경우).
    """
    text = path.read_text(encoding="utf-8", errors="replace")
    if re.search(r"\babstract\s+(?:\w+\s+)*class\s+" + re.escape(path.stem) + r"\b", text):
        return False
    if _TEST_MARK.search(text):
        return True
    m = re.search(r"\bclass\s+" + re.escape(path.stem) + r"\b[^{]*?\bextends\s+(\w+)", text)
    return bool(m and m.group(1) in stems)


def _class_name(path: pathlib.Path, test_dir: pathlib.Path) -> str:
    return ".".join(path.relative_to(test_dir).with_suffix("").parts)


def find_classes(test_dir: pathlib.Path = DEFAULT_TEST_DIR) -> list[str]:
    """이름 규칙에 맞는 클래스 전부(묶음에 넣는 대상)."""
    return sorted(_class_name(p, test_dir) for p in test_dir.rglob("*.java") if _NAME.match(p.stem))


def find_optional_classes(test_dir: pathlib.Path = DEFAULT_TEST_DIR) -> list[str]:
    """이름 규칙에 맞지만 테스트가 없을 것 같은 클래스. 집계에서 실행 기록이 없어도 실패로 보지 않는다."""
    stems = {p.stem for p in test_dir.rglob("*.java")}
    return sorted(
        _class_name(p, test_dir) for p in test_dir.rglob("*.java") if _NAME.match(p.stem) and not _has_tests(p, stems)
    )


def load_durations(path: pathlib.Path = DEFAULT_DURATIONS) -> dict[str, float]:
    result: dict[str, float] = {}
    if not path.is_file():
        return result
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) != 2:
            continue
        try:
            result[parts[0]] = float(parts[1])
        except ValueError:
            continue
    return result


def split(classes: list[str], durations: dict[str, float], shards: int) -> list[list[str]]:
    if shards < 1:
        raise ValueError("shards는 1 이상이어야 한다")
    weight = {c: durations.get(c, DEFAULT_SECONDS) for c in classes}
    totals = [0.0] * shards
    bins: list[list[str]] = [[] for _ in range(shards)]
    for c in sorted(set(classes), key=lambda c: (-weight[c], c)):
        i = min(range(shards), key=lambda k: (totals[k], k))
        bins[i].append(c)
        totals[i] += weight[c]
    return [sorted(b) for b in bins]


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--shards", type=int, default=1)
    ap.add_argument("--index", type=int, help="1부터 shards까지")
    ap.add_argument("--summary", action="store_true")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--list-optional", action="store_true")
    ap.add_argument("--test-dir", type=pathlib.Path, default=DEFAULT_TEST_DIR)
    ap.add_argument("--durations", type=pathlib.Path, default=DEFAULT_DURATIONS)
    args = ap.parse_args(argv)

    classes = find_classes(args.test_dir)
    if args.list:
        print("\n".join(classes))
        return 0
    if args.list_optional:
        print("\n".join(find_optional_classes(args.test_dir)))
        return 0
    if args.shards < 1:
        ap.error("--shards는 1 이상이어야 한다")
    durations = load_durations(args.durations)
    bins = split(classes, durations, args.shards)
    if args.summary:
        for i, b in enumerate(bins, 1):
            print(f"shard {i}: 클래스 {len(b)}개, 예상 {sum(durations.get(c, DEFAULT_SECONDS) for c in b):.1f}초")
        print(f"합계: 묶음에 들어간 클래스 {len(classes)}개")
        optional = find_optional_classes(args.test_dir)
        print(f"실행 기록이 없어도 되는 클래스 {len(optional)}개: {', '.join(optional)}")
        return 0
    if args.index is None or not 1 <= args.index <= args.shards:
        ap.error("--index는 1부터 --shards까지여야 한다")
    print(",".join(bins[args.index - 1]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
