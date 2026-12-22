// 요청 한 건·묶음을 보내고 합격선 계산용 지표를 남긴다. 응답 본문, 토큰, 비밀번호, 이메일은 어디에도 기록하지 않는다.
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';

const API = '/api/v1';

// 합격선 계산에 쓰는 실패율. 예상한 응답(spec.expect)이 아니면 실패다. read·write만 scope=core다.
export const reqFailed = new Rate('req_failed');
// 응답 분류(2xx·3xx·4xx·5xx·net)별 건수. 요청 이름별 상세 코드 분포는 --out json으로 본다(README).
export const respClass = new Counter('resp_class');
// 쓰기에서 시험 설계상 겹칠 수 있는 충돌(이미 좋아요함 등). 실패로 세지 않고 따로 센다.
export const writeConflicts = new Counter('write_conflicts');

// 요청 이름 → kind. 요청 이름 태그(name)는 주소에 번호가 들어가도 하나다.
export const NAMES = {
  'POST /auth/refresh no cookie': 'read',
  'GET /subscription/plan': 'read',
  'GET /members/me': 'read',
  'GET /notifications/unread-count': 'read',
  'GET /price-regions': 'read',
  'GET /items': 'read',
  'GET /prices/latest': 'read',
  'GET /prices': 'read',
  'GET /price-predictions': 'read',
  'GET /posts': 'read',
  'GET /posts by item': 'read',
  'GET /posts/<id>': 'read',
  'GET /posts/<id>/comments': 'read',
  'GET /members/me/challenges': 'read',
  'GET /watch-groups': 'read',
  'GET /watch-groups/<id>': 'read',
  'GET /notifications': 'read',
  'GET /members/<id>/posts': 'read',
  'GET /subscription': 'read',
  'POST /posts/<id>/likes': 'write',
  'DELETE /posts/<id>/likes': 'write',
  'POST /posts/<id>/comments': 'write',
  'POST /posts': 'write',
  'POST /watch-groups/<id>/items': 'write',
  'DELETE /watch-groups/<id>/items/<id>': 'write',
  'GET image profile': 'image',
  'GET image post': 'image',
  'GET /notifications/stream': 'stream',
};

export const KINDS = ['read', 'write', 'image', 'stream'];

function stageFor(kind, stageOf) {
  return stageOf && (kind === 'read' || kind === 'write') ? stageOf() : undefined;
}


function statusClass(status) {
  if (status >= 200 && status < 300) return '2xx';
  if (status >= 300 && status < 400) return '3xx';
  if (status >= 400 && status < 500) return '4xx';
  if (status >= 500) return '5xx';
  return 'net';
}

/**
 * spec: { method, path 또는 url, name, token?, json?, headers?, expect?, conflict?, timeout? }
 * kind는 NAMES에서 가져온다. setup·teardown용 요청은 name을 NAMES에 두지 않고 kind: 'setup'을 쓴다.
 */
function build(base, spec, stage) {
  const kind = spec.kind || NAMES[spec.name];
  if (kind === undefined) {
    throw new Error('알 수 없는 요청 이름: ' + spec.name);
  }
  const expect = spec.expect || [200];
  const headers = Object.assign({ Accept: 'application/json' }, spec.headers || {});
  if (spec.token) {
    headers.Authorization = 'Bearer ' + spec.token;
  }
  let body = null;
  if (spec.json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(spec.json);
  }
  const params = {
    headers: headers,
    tags: { name: spec.name, kind: kind },
    responseCallback: http.expectedStatuses.apply(http, expect.concat(spec.conflict || [])),
  };
  if (stage !== undefined && (kind === 'read' || kind === 'write')) {
    params.tags.stage = stage;
  }
  if (spec.timeout) {
    params.timeout = spec.timeout;
  }
  if (spec.responseType) {
    params.responseType = spec.responseType;
  }
  return [spec.method, spec.url || base + API + spec.path, body, params];
}

function record(spec, kind, res, stage) {
  const expect = spec.expect || [200];
  const conflict = spec.conflict || [];
  const isConflict = conflict.indexOf(res.status) >= 0;
  // SSE는 끝나지 않는 응답이라 정해 둔 시간이 지나 끊기는 것(timeout, error_code 1050)이 정상 종료다.
  // 응답 머리(waiting > 0)까지 받은 뒤 시간이 다 되어 끊긴 경우만 정상이다. 서버가 응답 없이 붙잡고만 있으면 실패다.
  const heldUntilTimeout = spec.okOnTimeout === true && res.status === 0 && res.error_code === 1050 && res.timings.waiting > 0;
  const ok = expect.indexOf(res.status) >= 0 || isConflict || heldUntilTimeout;
  if (kind !== 'setup' && kind !== 'cleanup') {
    const tags = { kind: kind, name: spec.name, scope: kind === 'read' || kind === 'write' ? 'core' : 'aux' };
    if (stage !== undefined && (kind === 'read' || kind === 'write')) {
      tags.stage = stage;
    }
    reqFailed.add(!ok, tags);
    respClass.add(1, { kind: kind, class: statusClass(res.status) });
    if (isConflict) {
      writeConflicts.add(1, { name: spec.name });
    }
  }
  return ok;
}

/**
 * stageOf(): 지금 단계 이름(문자열) 또는 undefined를 돌려주는 함수. 주면 read·write 요청에 stage 태그를 붙인다.
 * 요청을 보내기 직전에 한 번 부르고, 같은 값을 실패율 지표에도 쓴다(묶음은 보내기 전 한 번).
 */
export function makeClient(baseUrl, stageOf) {
  return {
    baseUrl: baseUrl,
    /** 요청 한 건. 응답 객체를 돌려준다(본문은 호출한 쪽이 필요한 만큼만 읽는다). */
    one(spec) {
      const kind = spec.kind || NAMES[spec.name];
      const stage = stageFor(kind, stageOf);
      const res = http.request.apply(http, build(baseUrl, spec, stage));
      record(spec, kind, res, stage);
      return res;
    },
    /** 화면 한 번에 나가는 요청 묶음(http.batch). */
    batch(specs) {
      const kinds = specs.map((s) => s.kind || NAMES[s.name]);
      const stage = stageOf ? stageOf() : undefined; // 묶음은 보내기 전 한 번 구한다. read·write가 아닌 요청에는 build·record가 붙이지 않는다.
      const responses = http.batch(specs.map((s) => build(baseUrl, s, stage)));
      responses.forEach((res, i) => record(specs[i], kinds[i], res, stage));
      return responses;
    },
  };
}

/** 응답 본문을 JSON으로 읽는다. 실패하면 null(본문은 기록하지 않는다). */
export function json(res) {
  if (res.status < 200 || res.status >= 300 || !res.body) {
    return null;
  }
  try {
    return res.json();
  } catch (e) {
    return null;
  }
}
