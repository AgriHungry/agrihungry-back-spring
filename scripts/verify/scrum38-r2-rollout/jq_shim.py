"""offline_test.sh 전용: jq가 없는 PC에서 smoke-profile-image.sh가 쓰는 `jq -r '.키[ // empty]' 파일` 형태만 처리한다."""

import json
import re
import sys

args = sys.argv[1:]
match = re.fullmatch(r"\.(\w+)( // empty)?", args[1]) if len(args) == 3 and args[0] == "-r" else None
if not match:
    sys.exit("jq_shim: unsupported arguments")
with open(args[2], encoding="utf-8") as handle:
    value = json.load(handle).get(match[1])
if value is None:
    if not match[2]:
        sys.stdout.buffer.write(b"null\n")
else:
    sys.stdout.buffer.write(f"{value}\n".encode())
