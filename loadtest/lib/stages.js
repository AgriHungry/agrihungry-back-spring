// 프로필의 단계(stage) 계산. k6 모듈을 쓰지 않는 순수 함수만 둔다(loadtest/check-stages.js가 k6로 값을 확인한다).
//
// 용어: k6 프로필은 [{ duration, target }] 목록이다. 여기서 "단계"는 목표 사용자 수가 같은 연속 구간이다.
//   - 그 수로 올라가는 구간(ramp)은 올라가는 쪽 단계에 넣는다.
//   - 0으로 내려가는 구간은 직전 단계에 넣는다(맨 앞이 0이면 그 구간만 단계 '0'이 된다).
//   예) stress: 100·150·200·300·400 다섯 단계. spike(0→200, 유지, 200→0): 200 한 단계.

/** '30s'·'2m30s'·'1h'·'1500ms' 같은 k6 시간 문자열을 밀리초로 바꾼다. 읽지 못하면 던진다. */
export function parseDurationMs(text) {
  const m = /^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?(?:(\d+)ms)?$/.exec(String(text));
  if (!m || text === '') {
    throw new Error('[loadtest] 시간 문자열을 읽지 못했습니다: ' + text);
  }
  return (Number(m[1] || 0) * 3600 + Number(m[2] || 0) * 60 + Number(m[3] || 0)) * 1000 + Number(m[4] || 0);
}

/**
 * 프로필 단계를 k6 단계와 이름 붙은 구간으로 바꾼다.
 * 배율이 1이면 k6 단계는 원래 값 그대로다. 배율을 주면 사용자 수는 반올림해 최소 1(0은 0 그대로),
 * 시간은 밀리초로 반올림해 최소 1ms다. 단계 이름은 배율과 상관없이 원래 사용자 수다.
 * 돌려주는 값: { k6Stages, groups: [{ name, startMs, endMs }], totalMs }
 */
export function planStages(profileStages, vuScale, durationScale) {
  const vu = vuScale === undefined ? 1 : vuScale;
  const dur = durationScale === undefined ? 1 : durationScale;
  const k6Stages = [];
  const groups = [];
  let at = 0;
  profileStages.forEach((s) => {
    const baseMs = parseDurationMs(s.duration);
    const ms = dur === 1 ? baseMs : Math.max(1, Math.round(baseMs * dur));
    k6Stages.push({
      duration: dur === 1 ? s.duration : ms + 'ms',
      target: vu === 1 || s.target === 0 ? s.target : Math.max(1, Math.round(s.target * vu)),
    });
    const last = groups[groups.length - 1];
    if (last && (s.target === 0 || s.target === Number(last.name))) {
      last.endMs = at + ms;
    } else {
      groups.push({ name: String(s.target), startMs: at, endMs: at + ms });
    }
    at += ms;
  });
  return { k6Stages: k6Stages, groups: groups, totalMs: at };
}

/**
 * 시나리오 시작부터 흐른 시간(ms)에 해당하는 단계 이름. 구간은 시작 포함·끝 제외라 경계 시각은 다음 단계다.
 * 범위 밖: 0보다 앞(또는 숫자가 아님)이면 첫 단계, 끝 이후(내려가기를 기다리는 중인 요청)는 마지막 단계다.
 * 단계가 없으면 undefined.
 */
export function stageAt(elapsedMs, groups) {
  if (groups.length === 0) {
    return undefined;
  }
  if (!(elapsedMs > groups[0].startMs)) {
    return groups[0].name;
  }
  for (let i = 0; i < groups.length; i++) {
    if (elapsedMs < groups[i].endMs) {
      return groups[i].name;
    }
  }
  return groups[groups.length - 1].name;
}
