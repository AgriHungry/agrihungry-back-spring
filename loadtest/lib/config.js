// 환경 변수 해석과 안전장치. 모듈을 읽는 순간(init 단계) 검사하므로 잘못된 설정이면 요청이 한 건도 나가기 전에 멈춘다.

import { planStages } from './stages.js';

const LOCAL_HOSTS = ['localhost', '127.0.0.1'];

export const PROFILE_NAMES = ['smoke', 'baseline', 'stress', 'spike', 'soak'];

// 각 프로필은 [{ duration, target }] 단계 목록이다(가상 사용자 수, ramping-vus). 0에서 시작한다.
export const PROFILES = {
  smoke: [
    { duration: '1s', target: 2 },
    { duration: '59s', target: 2 },
  ],
  baseline: [
    { duration: '1m', target: 100 },
    { duration: '10m', target: 100 },
  ],
  stress: [
    { duration: '30s', target: 100 }, { duration: '2m30s', target: 100 },
    { duration: '30s', target: 150 }, { duration: '2m30s', target: 150 },
    { duration: '30s', target: 200 }, { duration: '2m30s', target: 200 },
    { duration: '30s', target: 300 }, { duration: '2m30s', target: 300 },
    { duration: '30s', target: 400 }, { duration: '2m30s', target: 400 },
  ],
  spike: [
    { duration: '10s', target: 200 },
    { duration: '1m', target: 200 },
    { duration: '30s', target: 0 },
  ],
  soak: [
    { duration: '1m', target: 100 },
    { duration: '24m', target: 100 },
  ],
};

// 흐름 비율: 비로그인 60%, 로그인 조회 30%, 쓰는 회원 10%.
export const MIX = { anonymous: 0.6, member: 0.3, writer: 0.1 };

function env(name) {
  const v = __ENV[name];
  return v === undefined || v === '' ? undefined : v;
}

function flag(name) {
  return env(name) === '1';
}

/** BASE_URL을 해석한다. 기본값은 없다. localhost·127.0.0.1이 아니면 ALLOW_REMOTE=1이 있어야 한다. */
export function resolveTarget() {
  const raw = env('BASE_URL');
  if (raw === undefined) {
    throw new Error(
      '\n[loadtest] BASE_URL이 없습니다. 기본값은 없습니다. 시험할 서버의 origin을 환경 변수로 주세요.\n' +
        '  예(로컬): -e BASE_URL=http://localhost:8080\n',
    );
  }
  const m = /^(https?):\/\/(\[[^\]]+\]|[^\/:?#@]+)(?::(\d+))?\/?$/i.exec(raw.trim());
  if (!m) {
    throw new Error(
      '\n[loadtest] BASE_URL 형식이 맞지 않습니다. 경로·계정 정보 없이 origin만 주세요(예: http://localhost:8080).\n',
    );
  }
  const hostname = m[2].toLowerCase();
  const local = LOCAL_HOSTS.indexOf(hostname) >= 0;
  if (!local && !flag('ALLOW_REMOTE')) {
    throw new Error(
      '\n[loadtest] 대상이 localhost·127.0.0.1이 아니라서 시작하지 않습니다. 요청은 한 건도 보내지 않았습니다.\n' +
        '  원격 서버를 시험하려면 그 서버 운영자의 승인을 받은 뒤 ALLOW_REMOTE=1을 함께 주세요.\n' +
        '  (loadtest/README.md의 "안전장치" 참고)\n',
    );
  }
  return { baseUrl: raw.trim().replace(/\/$/, ''), hostname: hostname, local: local };
}

/**
 * 프로필을 해석한다. VU_SCALE·DURATION_SCALE은 대상이 로컬일 때만 듣는다(원격에서는 무시하고 ignoredScale에 담는다).
 * stages: k6에 넘길 단계, groups: stage 태그용 구간(단계가 둘 이상일 때만 태그를 붙인다), scaled: 배율을 적용했는지.
 */
export function resolveProfile(local, cfg) {
  const name = env('PROFILE');
  if (name === undefined || !PROFILES[name]) {
    throw new Error(
      '\n[loadtest] PROFILE이 없거나 알 수 없는 값입니다. ' + PROFILE_NAMES.join(' | ') + ' 중 하나를 주세요.\n',
    );
  }
  const asked = cfg.vuScale !== undefined || cfg.durationScale !== undefined;
  const plan = local
    ? planStages(PROFILES[name], cfg.vuScale, cfg.durationScale)
    : planStages(PROFILES[name]);
  return {
    name: name,
    stages: plan.k6Stages,
    groups: plan.groups,
    totalMs: plan.totalMs,
    tagStages: plan.groups.length >= 2,
    scaled: local && asked,
    ignoredScale: !local && asked,
  };
}

export function settings() {
  const num = (name, dflt) => {
    const v = Number(env(name));
    return env(name) !== undefined && isFinite(v) && v > 0 ? v : dflt;
  };
  return {
    writeEnabled: flag('WRITE_ENABLED'),
    // 자동 중단은 로컬 연습에서만 끌 수 있다(ABORT_ON_FAIL=0). 원격 대상에서는 이 값을 무시한다.
    abortOnFailOff: env('ABORT_ON_FAIL') === '0',
    // 로컬 연습용 축소(VU_SCALE: 사용자 수 배율, DURATION_SCALE: 시간 배율). 양수만 받는다. 원격 대상에서는 resolveProfile이 무시한다.
    vuScale: num('VU_SCALE', undefined),
    durationScale: num('DURATION_SCALE', undefined),
    imagesEnabled: flag('IMAGES_ENABLED'),
    // 화면이 보내는 refresh의 Origin(운영 화면 origin). 없으면 Origin 없이 보내고 서버는 403으로 거절한다.
    frontOrigin: env('FRONT_ORIGIN'),
    loadPosts: Math.floor(num('LOAD_POSTS', 5)),
    // 쓰는 회원 열 번에 한 번쯤 글 작성·관찰 항목 추가를 한다(CREATE_EVERY=10). 로컬 연습에서 자주 타려면 1.
    createEvery: Math.floor(num('CREATE_EVERY', 10)),
    streamHoldSec: num('STREAM_HOLD_SEC', 45),
    ssePerAccount: Math.floor(num('SSE_PER_ACCOUNT', 4)),
    accountsFile: env('LOAD_ACCOUNTS_FILE'),
    resultsDir: env('RESULTS_DIR') || 'loadtest/results',
  };
}

/** 계정 파일을 읽는다(init 단계에서만 호출). 변수가 없으면 빈 목록, 변수가 있는데 읽을 수 없으면 멈춘다. */
export function loadAccounts(path) {
  if (path === undefined) {
    return [];
  }
  let parsed;
  try {
    parsed = JSON.parse(open(path));
  } catch (e) {
    throw new Error(
      '\n[loadtest] LOAD_ACCOUNTS_FILE을 읽지 못했습니다(경로 오타이거나 JSON이 아닙니다. 상대 경로는 loadtest/ 폴더 기준이니 절대 경로를 권장). 비로그인만 돌리려면 이 변수를 빼세요.\n',
    );
  }
  if (!Array.isArray(parsed) || parsed.some((a) => !a || typeof a.email !== 'string' || typeof a.password !== 'string')) {
    throw new Error('\n[loadtest] 계정 파일 형식은 [{"email":"…","password":"…"}] 입니다.\n');
  }
  return parsed.map((a) => ({ email: a.email, password: a.password }));
}
