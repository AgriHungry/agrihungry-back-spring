// stageAt·planStages 경계값 확인(서버에 요청을 보내지 않는다). 실행: k6 run loadtest/check-stages.js
// 실패하면 던져서 종료 코드가 0이 아니게 한다.
import { PROFILES } from './lib/config.js';
import { planStages, stageAt, parseDurationMs } from './lib/stages.js';

export const options = { vus: 1, iterations: 1 };

let failed = 0;
let total = 0;
function expect(label, actual, want) {
  total++;
  const ok = JSON.stringify(actual) === JSON.stringify(want);
  if (!ok) failed++;
  console.log((ok ? 'ok   ' : 'FAIL ') + label + ' -> ' + JSON.stringify(actual) + (ok ? '' : ' (기대 ' + JSON.stringify(want) + ')'));
}

export default function () {
  expect('parse 2m30s', parseDurationMs('2m30s'), 150000);
  expect('parse 1500ms', parseDurationMs('1500ms'), 1500);
  expect('parse 1h', parseDurationMs('1h'), 3600000);

  // stress 원본: 단계마다 30초 올리고 2분 30초 유지 = 3분(180000ms).
  const full = planStages(PROFILES.stress);
  expect('stress 단계 이름', full.groups.map((g) => g.name), ['100', '150', '200', '300', '400']);
  expect('stress 전체 시간(ms)', full.totalMs, 900000);
  expect('stress 단계 구간', full.groups.map((g) => [g.startMs, g.endMs]), [[0, 180000], [180000, 360000], [360000, 540000], [540000, 720000], [720000, 900000]]);
  const at = (ms) => stageAt(ms, full.groups);
  expect('0ms (첫 단계 시작)', at(0), '100');
  expect('1ms', at(1), '100');
  expect('15000ms (100으로 올라가는 중)', at(15000), '100');
  expect('179999ms (100의 끝)', at(179999), '100');
  expect('180000ms (150의 시작)', at(180000), '150');
  expect('195000ms (150으로 올라가는 중)', at(195000), '150');
  expect('359999ms', at(359999), '150');
  expect('360000ms', at(360000), '200');
  expect('540000ms', at(540000), '300');
  expect('719999ms', at(719999), '300');
  expect('720000ms (400의 시작)', at(720000), '400');
  expect('735000ms (400으로 올라가는 중)', at(735000), '400');
  expect('899999ms (마지막 구간의 끝)', at(899999), '400');
  expect('900000ms (끝)', at(900000), '400');
  expect('범위 밖: 음수', at(-5), '100');
  expect('범위 밖: NaN', at(NaN), '100');
  expect('범위 밖: 끝 이후(내려가기 대기)', at(900000 + 30000), '400');
  expect('빈 단계 목록', stageAt(1000, []), undefined);

  // 마지막에 0으로 내려가는 구간은 직전 단계에 들어간다(spike). 단계는 하나뿐이라 태그는 붙지 않는다.
  const spike = planStages(PROFILES.spike);
  expect('spike 단계', spike.groups, [{ name: '200', startMs: 0, endMs: 100000 }]);
  expect('spike 내려가는 구간(95s)', stageAt(95000, spike.groups), '200');
  // 직접 만든 프로필: 올랐다가 0으로 내려오는 구간이 중간에 낀 경우도 직전 단계에 넣는다.
  const mixed = planStages([
    { duration: '10s', target: 10 }, { duration: '10s', target: 10 },
    { duration: '10s', target: 0 },
    { duration: '10s', target: 20 }, { duration: '10s', target: 0 },
  ]);
  expect('mixed 단계', mixed.groups, [{ name: '10', startMs: 0, endMs: 30000 }, { name: '20', startMs: 30000, endMs: 50000 }]);
  expect('mixed 0으로 내려가는 구간(25s)', stageAt(25000, mixed.groups), '10');
  expect('mixed 마지막 내려가는 구간(45s)', stageAt(45000, mixed.groups), '20');
  expect('smoke/baseline/soak는 단계 1개', ['smoke', 'baseline', 'soak'].map((n) => planStages(PROFILES[n]).groups.length), [1, 1, 1]);

  // 배율: 이름은 원래 사용자 수, 구간은 시간 배율을 따른다.
  const small = planStages(PROFILES.stress, 0.01, 0.1);
  expect('축소 단계 이름', small.groups.map((g) => g.name), ['100', '150', '200', '300', '400']);
  expect('축소 사용자 수', small.k6Stages.filter((_, i) => i % 2 === 1).map((s) => s.target), [1, 2, 2, 3, 4]);
  expect('축소 전체 시간(ms)', small.totalMs, 90000);
  expect('축소 구간 경계', stageAt(18000, small.groups) + '/' + stageAt(17999, small.groups), '150/100');
  expect('0 목표는 배율에 상관없이 0', planStages(PROFILES.spike, 0.5, 1).k6Stages[2].target, 0);

  console.log('stageAt 확인 ' + (total - failed) + '/' + total + ' 통과');
  if (failed > 0) {
    throw new Error('stageAt 확인 ' + failed + '건 실패');
  }
}
