#!/usr/bin/env bash
# SCRUM-76: 체크아웃한 dev 커밋으로 앱 이미지를 만든다(레지스트리 없이 배포 호스트에서 빌드).
# 사용: git fetch origin dev && git checkout --detach origin/dev && bash deploy/build-image.sh
# 빌드 컨텍스트는 그 커밋의 추적 파일(git archive)뿐이라 prod.env·secrets/·미커밋 변경이 이미지에 들어가지 않는다.
# 마지막 줄에 이미지 참조(agrihungry-be:<커밋 12자>)를 출력한다. prod.env의 APP_IMAGE에 넣는다.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
die() { echo "build-image: $*" >&2; exit 1; }

[[ -z $(git status --porcelain --untracked-files=no) ]] || die "추적 파일에 미커밋 변경이 있다"
sha=$(git rev-parse --verify 'HEAD^{commit}')
git rev-parse --verify --quiet refs/remotes/origin/dev >/dev/null || die "origin/dev가 없다. git fetch origin dev 후 다시 실행한다"
git merge-base --is-ancestor "$sha" refs/remotes/origin/dev || die "HEAD($sha)가 origin/dev에 포함된 커밋이 아니다"

tag="agrihungry-be:${sha:0:12}"
git -c core.autocrlf=false archive --format=tar "$sha" \
  | docker build --pull --label "org.opencontainers.image.revision=$sha" --tag "$tag" - >&2
echo "source=$sha" >&2
echo "$tag"
