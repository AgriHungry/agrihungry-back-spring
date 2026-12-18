// SCRUM-160 k6 부하 시험 진입점. 사용법은 loadtest/README.md.
//   k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=smoke loadtest/main.js
import { sleep } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { resolveTarget, resolveProfile, settings, loadAccounts, MIX } from './lib/config.js';
import { makeClient, NAMES, KINDS } from './lib/api.js';
import { discover, loginAll, prepareWrites, cleanupSession, reportCleanup } from './lib/data.js';
import { anonymousFlow, memberFlow, writerFlow } from './lib/flows.js';
import { summarize } from './lib/summary.js';

// init 단계: 설정이 잘못되었거나 원격 잠금에 걸리면 여기서 멈춘다(요청 0건).
const target = resolveTarget();
const profile = resolveProfile();
const cfg = settings();
const accounts = loadAccounts(cfg.accountsFile);
const client = makeClient(target.baseUrl);

const flowRuns = new Counter('flow_runs');
const FLOWS = ['anonymous', 'member', 'writer'];
const CLASSES = ['2xx', '3xx', '4xx', '5xx', 'net'];

// 로그인 가상 사용자(회원 30% + 쓰는 회원 10%) 몫만큼 SSE 연결을 붙잡아 둔다. 회원당 동시 연결 상한(서버 기본 5)을 넘지 않게 계정 수로 막는다.
const SSE_SHARE = MIX.member + MIX.writer;
const sseCap = accounts.length * cfg.ssePerAccount;

function scenarios() {
  const out = {
    journey: {
      executor: 'ramping-vus',
      exec: 'journey',
      startVUs: 0,
      stages: profile.stages,
      gracefulRampDown: '30s',
      gracefulStop: '30s',
    },
  };
  if (accounts.length > 0) {
    out.stream = {
      executor: 'ramping-vus',
      exec: 'stream',
      startVUs: 0,
      stages: profile.stages.map((s) => ({
        duration: s.duration,
        target: Math.min(sseCap, Math.ceil(s.target * SSE_SHARE)),
      })),
      gracefulRampDown: '5s',
      gracefulStop: '5s',
    };
  }
  return out;
}

// 합격선과 자동 중단. 누적 값으로 평가하므로 "이어질 때"는 근사다(README "한계").
function thresholds() {
  const abort = !(cfg.abortOnFailOff && target.local);
  const t = {
    'http_req_duration{kind:read}': ['p(95)<500', abort ? { threshold: 'p(95)<3000', abortOnFail: true, delayAbortEval: '1m' } : 'p(95)<3000'],
    'http_req_duration{kind:write}': ['p(95)<1000'],
    'req_failed{scope:core}': ['rate<0.01', abort ? { threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' } : 'rate<0.05'],
  };
  // 아래는 합격선이 아니다. k6가 하위 지표를 요약에 싣게 하려는 항상 참인 식이다.
  Object.keys(NAMES).forEach((name) => {
    t['http_req_duration{name:' + name + '}'] = ['p(95)>=0'];
    t['http_reqs{name:' + name + '}'] = ['count>=0'];
    t['req_failed{name:' + name + '}'] = ['rate>=0'];
  });
  KINDS.forEach((kind) => {
    t['http_reqs{kind:' + kind + '}'] = ['count>=0'];
    t['req_failed{kind:' + kind + '}'] = ['rate>=0'];
    CLASSES.forEach((c) => {
      t['resp_class{kind:' + kind + ',class:' + c + '}'] = ['count>=0'];
    });
  });
  FLOWS.forEach((f) => {
    t['flow_runs{flow:' + f + '}'] = ['count>=0'];
  });
  return t;
}

export const options = {
  scenarios: scenarios(),
  thresholds: thresholds(),
  setupTimeout: '5m',
  teardownTimeout: '5m',
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  noConnectionReuse: false,
  userAgent: 'agrihungry-loadtest-k6/1',
};

export function setup() {
  const data = discover(client);
  data.runId = Date.now().toString(36);
  data.sessions = [];
  data.loadPostIds = [];
  if (accounts.length > 0) {
    data.sessions = loginAll(client, accounts, cfg.frontOrigin);
  }
  if (cfg.writeEnabled) {
    if (data.sessions.length === 0) {
      console.warn('[loadtest] WRITE_ENABLED=1이지만 로그인된 계정이 없어 쓰기는 하지 않는다.');
    } else {
      try {
        data.loadPostIds = prepareWrites(client, data.sessions, data.runId, cfg.loadPosts);
      } catch (e) {
        reportCleanup(data.sessions.map((s) => cleanupSession(client, s)));
        throw e;
      }
      if (data.loadPostIds.length === 0) {
        console.warn('[loadtest] [LOAD] 글을 만들지 못해 쓰기는 하지 않는다.');
      }
    }
  }
  console.log(
    '[loadtest] 프로필=' + profile.name + ' 대상=' + (target.local ? '로컬' : '원격') +
      ' 계정=' + data.sessions.length + '/' + accounts.length +
      ' 쓰기=' + (cfg.writeEnabled && data.loadPostIds.length > 0 ? '켬' : '끔') +
      ' 이미지=' + (cfg.imagesEnabled ? '켬' : '끔') +
      ' 지역·품목 조합=' + data.combos.length + ' 읽을 글=' + data.postIds.length,
  );
  return data;
}

function chooseFlow(data) {
  if (data.sessions.length === 0) {
    return 'anonymous';
  }
  const r = Math.random();
  if (r < MIX.anonymous) return 'anonymous';
  if (r < MIX.anonymous + MIX.member) return 'member';
  // 쓰기를 끈 경우 쓰는 회원 몫은 로그인 조회로 돌린다.
  return data.loadPostIds.length > 0 ? 'writer' : 'member';
}

export function journey(data) {
  const flow = chooseFlow(data);
  flowRuns.add(1, { flow: flow });
  const n = exec.scenario.iterationInTest;
  const ctx = {
    client: client,
    cfg: cfg,
    data: data,
    session: flow === 'anonymous' ? null : data.sessions[n % data.sessions.length],
    accountCount: data.sessions.length,
  };
  if (flow === 'anonymous') anonymousFlow(ctx);
  else if (flow === 'member') memberFlow(ctx);
  else writerFlow(ctx);
}

// SSE: 연결을 붙잡고 있다가 정해진 시간(STREAM_HOLD_SEC ±20%)에 끊고 다시 붙인다. k6 기본 기능은 스트림을 읽지 못하므로
// 연결 유지·수락(200 또는 429)만 본다. 이벤트 수신은 확인하지 않는다(README "한계").
export function stream(data) {
  if (data.sessions.length === 0) {
    sleep(5);
    return;
  }
  const session = data.sessions[exec.scenario.iterationInTest % data.sessions.length];
  const holdMs = Math.round(cfg.streamHoldSec * 1000 * (0.8 + Math.random() * 0.4));
  client.one({
    method: 'GET',
    path: '/notifications/stream',
    name: 'GET /notifications/stream',
    token: session.token,
    headers: { Accept: 'text/event-stream' },
    timeout: holdMs + 'ms',
    okOnTimeout: true,
    expect: [200],
  });
  sleep(1 + Math.random() * 2);
}

export function teardown(data) {
  if (!cfg.writeEnabled || data.sessions.length === 0) {
    return;
  }
  reportCleanup(data.sessions.map((s) => cleanupSession(client, s)));
}

export function handleSummary(data) {
  return summarize(data, { profile: profile.name, local: target.local, cfg: cfg, accounts: accounts.length });
}
