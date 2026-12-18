// handleSummary: 요약(JSON과 사람이 읽는 글)을 결과 폴더에 쓴다. 응답 본문·토큰·이메일은 요약에 들어갈 수 없다(지표 값만 쓴다).
import { NAMES, KINDS } from './api.js';

const CLASSES = ['2xx', '3xx', '4xx', '5xx', 'net'];
const FLOWS = ['anonymous', 'member', 'writer'];

function metric(data, key) {
  return data.metrics[key];
}

function values(data, key) {
  const m = metric(data, key);
  return m && m.values ? m.values : null;
}

function ms(v) {
  return v === null || v === undefined ? null : Math.round(v * 10) / 10;
}

function pct(v) {
  return v === null || v === undefined ? null : Math.round(v * 10000) / 100;
}

function stat(data, suffix) {
  const d = values(data, 'http_req_duration{' + suffix + '}');
  const c = values(data, 'http_reqs{' + suffix + '}');
  const f = values(data, 'req_failed{' + suffix + '}');
  const count = c ? c.count : 0;
  return {
    count: count,
    rps: c ? Math.round(c.rate * 100) / 100 : 0,
    failRatePct: count > 0 && f ? pct(f.rate) : null,
    p50: count > 0 && d ? ms(d.med) : null,
    p95: count > 0 && d ? ms(d['p(95)']) : null,
    p99: count > 0 && d ? ms(d['p(99)']) : null,
  };
}

function stageStat(data, name) {
  const read = stat(data, 'kind:read,stage:' + name);
  const write = stat(data, 'kind:write,stage:' + name);
  const f = values(data, 'req_failed{scope:core,stage:' + name + '}');
  const total = read.count + write.count;
  return {
    stage: name,
    read: { count: read.count, p50: read.p50, p95: read.p95, p99: read.p99 },
    write: { count: write.count, p95: write.p95 },
    failRatePct: total > 0 && f ? pct(f.rate) : null,
  };
}

function verdict(data, key) {
  const m = metric(data, key);
  if (!m || !m.thresholds) return [];
  return Object.keys(m.thresholds).map((expr) => ({ metric: key, expr: expr, ok: m.thresholds[expr].ok }));
}

export function summarize(data, info) {
  const durationSec = Math.round(data.state.testRunDurationMs / 1000);
  const planned = Math.round(info.profile.totalMs / 1000);
  const kinds = {};
  KINDS.forEach((k) => {
    kinds[k] = stat(data, 'kind:' + k);
    kinds[k].classes = {};
    CLASSES.forEach((c) => {
      const v = values(data, 'resp_class{kind:' + k + ',class:' + c + '}');
      kinds[k].classes[c] = v ? v.count : 0;
    });
  });
  const names = Object.keys(NAMES).map((n) => Object.assign({ name: n, kind: NAMES[n] }, stat(data, 'name:' + n)));
  const flows = {};
  FLOWS.forEach((f) => {
    const v = values(data, 'flow_runs{flow:' + f + '}');
    flows[f] = v ? v.count : 0;
  });
  const conflicts = values(data, 'write_conflicts');
  const checks = []
    .concat(verdict(data, 'http_req_duration{kind:read}'))
    .concat(verdict(data, 'http_req_duration{kind:write}'))
    .concat(verdict(data, 'req_failed{scope:core}'));
  const result = {
    profile: info.profile.name,
    scaled: info.profile.scaled ? { vuScale: info.cfg.vuScale || 1, durationScale: info.cfg.durationScale || 1 } : undefined,
    target: info.local ? 'local' : 'remote',
    note: info.local ? '로컬 연습 결과다. 운영 성능 근거로 쓰지 않는다.' : undefined,
    finishedAt: new Date().toISOString(),
    durationSec: durationSec,
    plannedSec: planned,
    endedEarly: durationSec < planned - 5,
    accountsInFile: info.accounts,
    writeEnabled: info.cfg.writeEnabled,
    imagesEnabled: info.cfg.imagesEnabled,
    passCriteria: checks,
    passed: checks.length > 0 && checks.every((c) => c.ok),
    flows: flows,
    writeConflicts: conflicts ? conflicts.count : 0,
    kinds: kinds,
    names: names,
    // 단계가 둘 이상인 프로필(stress)만. 단계 이름은 목표 사용자 수(축소 실행이어도 원래 값). 결과 문서 5.4 표를 채운다.
    stages: info.profile.tagStages ? info.profile.groups.map((g) => stageStat(data, g.name)) : undefined,
  };

  const lines = [];
  lines.push('SCRUM-160 부하 시험 요약 (' + info.profile.name + ', ' + (info.local ? '로컬' : '원격') + ')');
  if (info.local) lines.push('※ 로컬 연습 결과다. 운영 성능 근거로 쓰지 않는다.');
  if (info.profile.scaled) lines.push('※ 축소 실행: VU_SCALE=' + result.scaled.vuScale + ' DURATION_SCALE=' + result.scaled.durationScale + ' (단계 이름은 원래 사용자 수)');
  lines.push('실행 ' + durationSec + '초 (계획 ' + planned + '초)' + (result.endedEarly ? ' - 계획보다 일찍 끝났다(자동 중단 또는 수동 중단 가능성)' : ''));
  lines.push('흐름: 비로그인 ' + flows.anonymous + ' · 로그인 조회 ' + flows.member + ' · 쓰는 회원 ' + flows.writer + (conflicts ? ' · 쓰기 충돌(409/404) ' + conflicts.count : ''));
  lines.push('');
  lines.push('합격선 (read p95<500ms, write p95<1000ms, 실패율<1%): ' + (result.passed ? '통과' : '미달 또는 판정 불가'));
  checks.forEach((c) => lines.push('  ' + (c.ok ? '[통과] ' : '[미달] ') + c.metric + '  ' + c.expr));
  lines.push('');
  lines.push('종류별');
  lines.push(['kind'.padEnd(8), 'count'.padStart(8), 'req/s'.padStart(8), 'fail%'.padStart(7), 'p50'.padStart(8), 'p95'.padStart(8), 'p99'.padStart(8), '  2xx/3xx/4xx/5xx/net'].join(' '));
  KINDS.forEach((k) => {
    const s = kinds[k];
    lines.push(
      [k.padEnd(8), String(s.count).padStart(8), String(s.rps).padStart(8), fmt(s.failRatePct).padStart(7), fmt(s.p50).padStart(8), fmt(s.p95).padStart(8), fmt(s.p99).padStart(8),
        '  ' + CLASSES.map((c) => s.classes[c]).join('/')].join(' '),
    );
  });
  if (result.stages) {
    lines.push('');
    lines.push('단계별 (단계 = 목표 사용자 수. ms). read·write만. 올라가는 구간은 올라가는 쪽 단계에 넣었다.');
    lines.push(['stage'.padEnd(6), 'rd count'.padStart(9), 'rd p50'.padStart(8), 'rd p95'.padStart(8), 'rd p99'.padStart(8), 'wr count'.padStart(9), 'wr p95'.padStart(8), 'fail%'.padStart(7)].join(' '));
    result.stages.forEach((g) => {
      lines.push(
        [g.stage.padEnd(6), String(g.read.count).padStart(9), fmt(g.read.p50).padStart(8), fmt(g.read.p95).padStart(8), fmt(g.read.p99).padStart(8), String(g.write.count).padStart(9), fmt(g.write.p95).padStart(8), fmt(g.failRatePct).padStart(7)].join(' '),
      );
    });
  }
  lines.push('');
  lines.push('요청 이름별 (ms). stream은 연결을 붙잡은 시간이라 응답 시간이 아니다.');
  lines.push(['name'.padEnd(40), 'kind'.padEnd(7), 'count'.padStart(7), 'req/s'.padStart(7), 'fail%'.padStart(7), 'p50'.padStart(8), 'p95'.padStart(8), 'p99'.padStart(8)].join(' '));
  const unused = [];
  names.forEach((n) => {
    if (n.count === 0) {
      unused.push(n.name);
      return;
    }
    lines.push([n.name.padEnd(40), n.kind.padEnd(7), String(n.count).padStart(7), String(n.rps).padStart(7), fmt(n.failRatePct).padStart(7), fmt(n.p50).padStart(8), fmt(n.p95).padStart(8), fmt(n.p99).padStart(8)].join(' '));
  });
  if (unused.length > 0) {
    lines.push('');
    lines.push('보내지 않은 요청: ' + unused.join(', '));
  }
  lines.push('');
  const text = lines.join('\n') + '\n';

  const stamp = new Date().toISOString().replace(/[-:]/g, '').replace(/\..*$/, '');
  const base = info.cfg.resultsDir + '/' + info.profile.name + '-' + stamp;
  const out = { stdout: text };
  out[base + '.json'] = JSON.stringify(result, null, 2);
  out[base + '.txt'] = text;
  return out;
}

function fmt(v) {
  return v === null || v === undefined ? '-' : String(v);
}
