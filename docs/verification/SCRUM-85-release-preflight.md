# SCRUM-85 첫 dev→main 릴리스 사전 점검 (2026-12-03)

> 후속 결과 (2026-12-23 기준): 첫 dev→main 릴리스는 2026-12-22 PR [#134](https://github.com/AgriHungry/agrihungry-back-spring/pull/134)로 병합됐다(`main` `d60bf19`, head `ae4fe33`에서 필수 체크 `ci`·`source-branch-guard` 성공). `labeler`는 이제 workflow 목록에 등록돼 있으나 실행 기록은 아직 없고, §3의 라벨 준비와 실동작 확인은 하지 않았다. 아래 `main` `17b49aa`·`dev` `5b01e28` 값은 2026-12-03 점검 시점이다.

## 결론

- `origin/dev` `5b01e28`는 `origin/main` `17b49aa`(초기 상태)에 **충돌 없이 합쳐진다.** 최초 릴리스 PR을 만들 수 있는 병합 상태다.
- 걸림돌이던 `git diff --check`의 trailing whitespace 2건(`.github/pull_request_template.md` 빈 bullet)은 이 브랜치에서 주석형 placeholder로 정리했다.
- `labeler`(`pull_request_target`)는 **main에 반영된 뒤 따로 여는 PR에서만** 실제 동작을 볼 수 있다. 첫 릴리스 PR 자체에서는 라벨이 붙지 않아도 정상이다.
- `dev` 5b01e28의 CI는 통과했다. 이 문서가 확인하는 릴리스 PR 검사와 자동 라벨 실동작은 최초 릴리스에서 확인한다. [dev CI](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47084886984).
- R2 배포(SCRUM-38)는 이 점검과 별개다.

## 1. 확인값

| 항목 | 값 | 출처 |
| --- | --- | --- |
| 기본 브랜치 | `main` | GitHub API |
| `main` 필수 체크 | `ci`, `source-branch-guard` | GitHub API (ruleset) |
| `dev` 필수 체크 | `ci` | GitHub API (ruleset) |
| 양쪽 공통 ruleset | PR 필수, 삭제 금지, force push 금지 | GitHub API |
| `main` HEAD | `17b49aad197b5ebe6cddc903c59d7eb1b9e45b6c` (초기 상태, `.github` 없음) | `git rev-parse origin/main` |
| `dev` HEAD | `5b01e283fd3d27cdd13f43229e6bdc4ef734e054` | `git rev-parse origin/dev` |
| main 대상 PR 이력 | 0 | GitHub API |
| 등록된 workflow | `labeler` 없음(기본 브랜치 main에 파일이 없어서) | GitHub API workflow 목록 |
| 병합 충돌 | 없음 | `git merge-tree --write-tree origin/main origin/dev` |
| whitespace | `.github/pull_request_template.md:5,8` 2건 → 이 브랜치에서 해소 | `git diff --check origin/main...origin/dev` |

dev의 workflow 트리거(정적 확인):

- `ci`: `pull_request`·`push` on `main`, `dev` → 릴리스 PR에서 실행된다.
- `source-branch-guard`: `pull_request` on `main` → head가 `dev` 또는 `hotfix/*`이면 통과.
- `labeler`: `pull_request_target` → 규칙 `.github/labeler.yml`(접두사 `feat/`·`fix/`·`hotfix/`·`refactor/`·`docs/`·`chore/`·`ci/`). `dev` head에는 맞는 규칙이 없다.

로컬에서 실제 guard 셸 구문을 실행해 `dev`와 `hotfix/SCRUM-85-release`가 허용되고,
`feat/SCRUM-85-release`와 `main`이 거부되는 것을 확인했다.

## 2. 첫 dev→main PR 순서

1. 이 브랜치(`docs/SCRUM-85-foundation-review`)를 dev에 PR로 합친다. dev 필수 체크 `ci` 통과 확인.
2. 다시 `git fetch` 후 `git diff --check origin/main...origin/dev`가 비어 있고 `git merge-tree --write-tree origin/main origin/dev`에 충돌이 없는지 확인.
3. base `main` ← head `dev` PR을 연다.
4. 필수 체크 `ci`, `source-branch-guard`가 둘 다 통과하는지 확인. `labeler`는 이 PR에서 실행되지 않거나 라벨이 없어도 정상이다(§3).
5. 리뷰 승인 후 merge. dev 브랜치는 삭제하지 않는다(ruleset이 막는다).
6. merge 뒤 `main` push `ci` 결과와 workflow 목록에 `labeler`가 생겼는지 확인.

## 3. 이후 라벨 동작 검증

`pull_request_target` workflow는 PR head가 아닌 **기본 브랜치 쪽 workflow 정의와 컨텍스트로** 실행된다. 그래서 main에 `labeler.yml`이 없는 지금은 등록조차 되지 않고, 첫 릴리스 PR로는 검증할 수 없다. 근거: [GitHub Docs – Securely using pull_request_target](https://docs.github.com/en/actions/reference/security/securely-using-pull_request_target).

1. 저장소의 대상 라벨을 먼저 준비한다. 조회 시 `bug`가 있고 `feature`·`refactor`·`docs`·`chore`가 없었다. 기존 workflow 권한으로는 기존 라벨만 적용하므로 저장소 관리자가 누락 라벨을 생성한다. [Labeler 권한 안내](https://github.com/actions/labeler#recommended-permissions).
2. §2 merge 후 dev에서 접두사 브랜치(예: `docs/SCRUM-85-labeler-check`)로 작은 문서 PR을 dev 대상으로 연다.
3. Actions에서 `labeler` 실행 성공과 PR의 `docs` 라벨을 확인한다.
4. 접두사가 다른 PR(예: `chore/…`)이 생기면 해당 라벨도 함께 확인한다.
5. 결과(실행 링크, 라벨)를 SCRUM-85에 남긴다.

참고: 현재 workflow는 checkout 없이 `actions/labeler@v7`만 쓰고 권한이 `contents: read`, `pull-requests: write`라서, PR head 코드를 실행하지 않는다.
