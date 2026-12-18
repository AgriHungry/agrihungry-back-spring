// setup()·teardown()·cleanup에서 쓰는 요청: 로그인, 운영 값 읽기, [LOAD] 글·관찰 그룹 만들기·지우기.
// 쓰기 대상은 시험이 직접 만든 것(제목 [LOAD]로 시작하는 글, 이름 [LOAD]로 시작하는 관찰 그룹)과 부하 계정 자신의 것뿐이다.
import { json } from './api.js';

export const LOAD_PREFIX = '[LOAD]';

const SETUP = 'setup';

function kindOf(label) {
  // 시험 본 요청과 이름이 섞이지 않게 setup 요청은 이름 앞에 'setup '을 붙인다.
  return { kind: SETUP, name: 'setup ' + label };
}

/** 계정마다 한 번만 로그인한다. 실패하면 그 계정은 건너뛴다(재시도하지 않는다: 이메일당 5회/15분 제한). */
export function loginAll(client, accounts, origin) {
  const sessions = [];
  accounts.forEach((account, i) => {
    const res = client.one(
      Object.assign(kindOf('POST /auth/login'), {
        method: 'POST',
        path: '/auth/login',
        json: { email: account.email, password: account.password },
      }),
    );
    const body = json(res);
    if (!body || !body.accessToken) {
      console.warn('[loadtest] 계정 #' + (i + 1) + ' 로그인 실패(status ' + res.status + '). 이 계정은 쓰지 않는다.');
      return;
    }
    const session = { token: body.accessToken, memberId: null, groupId: null };
    const me = client.one(
      Object.assign(kindOf('GET /members/me'), { method: 'GET', path: '/members/me', token: session.token }),
    );
    const profile = json(me);
    if (!profile || typeof profile.memberId !== 'number') {
      console.warn('[loadtest] 계정 #' + (i + 1) + ' 프로필 조회 실패(status ' + me.status + '). 이 계정은 쓰지 않는다.');
      return;
    }
    session.memberId = profile.memberId;
    sessions.push(session);
  });
  return sessions;
}

function get(client, label, path, token) {
  return json(client.one(Object.assign(kindOf(label), { method: 'GET', path: path, token: token })));
}

/** 지역·품목·글·챌린지 값은 코드에 두지 않고 API로 읽어 온다. 비어 있어도 시험은 계속한다. */
export function discover(client) {
  const found = { combos: [], postIds: [], postPages: 1, memberIds: [] };
  const regions = get(client, 'GET /price-regions', '/price-regions');
  if (Array.isArray(regions)) {
    regions.slice(0, 5).forEach((r) => {
      const items = get(client, 'GET /items', '/items?region=' + encodeURIComponent(r.regionCode));
      if (Array.isArray(items)) {
        items.slice(0, 20).forEach((it) => found.combos.push({ region: r.regionCode, itemId: it.itemId }));
      }
    });
  }
  const posts = get(client, 'GET /posts', '/posts?page=1&size=50');
  if (posts && Array.isArray(posts.content)) {
    posts.content.forEach((p) => {
      if (typeof p.title === 'string' && p.title.indexOf(LOAD_PREFIX) === 0) {
        return; // 시험이 만든 글은 읽기 대상에서 뺀다.
      }
      found.postIds.push(p.postId);
      if (p.author && typeof p.author.memberId === 'number') {
        found.memberIds.push(p.author.memberId);
      }
    });
    found.postPages = Math.max(1, Math.min(posts.totalPages || 1, 20));
  }
  return found;
}

function createPost(client, session, title) {
  const res = client.one(
    Object.assign(kindOf('POST /posts'), {
      method: 'POST',
      path: '/posts',
      token: session.token,
      expect: [201],
      json: { category: 'FREE', title: title, content: '부하 시험이 만든 글입니다. 시험이 끝나면 지워집니다.' },
    }),
  );
  const body = json(res);
  return body && typeof body.postId === 'number' ? body.postId : null;
}

function createGroup(client, session, name) {
  const res = client.one(
    Object.assign(kindOf('POST /watch-groups'), {
      method: 'POST',
      path: '/watch-groups',
      token: session.token,
      expect: [201],
      json: { name: name, items: [] },
    }),
  );
  const body = json(res);
  return body && typeof body.groupId === 'number' ? body.groupId : null;
}

/** WRITE_ENABLED=1일 때만 부른다. [LOAD] 글 몇 개를 계정에 나눠 만들고, 계정마다 [LOAD] 관찰 그룹 하나를 만든다. */
export function prepareWrites(client, sessions, runId, postCount) {
  const posts = [];
  for (let i = 0; i < postCount; i++) {
    const owner = sessions[i % sessions.length];
    const id = createPost(client, owner, LOAD_PREFIX + ' ' + runId + ' #' + (i + 1));
    if (id !== null) {
      posts.push(id);
    }
  }
  sessions.forEach((s) => {
    s.groupId = createGroup(client, s, LOAD_PREFIX + ' ' + runId);
  });
  return posts;
}

/**
 * 부하 계정 자신의 [LOAD] 글과 [LOAD] 관찰 그룹을 모두 지우고 남은 건수를 돌려준다.
 * 다른 회원의 것, [LOAD]로 시작하지 않는 것은 건드리지 않는다.
 */
export function cleanupSession(client, session) {
  const result = { deletedPosts: 0, deletedGroups: 0, remainingPosts: 0, remainingGroups: 0, errors: 0 };
  const mine = () => {
    const titles = [];
    for (let page = 1; page <= 20; page++) {
      const body = get(client, 'GET /members/<id>/posts', '/members/' + session.memberId + '/posts?page=' + page + '&size=100', session.token);
      if (!body || !Array.isArray(body.content)) {
        result.errors++;
        break;
      }
      body.content.forEach((p) => {
        if (typeof p.title === 'string' && p.title.indexOf(LOAD_PREFIX) === 0) {
          titles.push(p.postId);
        }
      });
      if (page >= body.totalPages) break;
    }
    return titles;
  };
  const groups = () => {
    const body = get(client, 'GET /watch-groups', '/watch-groups', session.token);
    if (!body || !Array.isArray(body.groups)) {
      result.errors++;
      return [];
    }
    return body.groups.filter((g) => typeof g.name === 'string' && g.name.indexOf(LOAD_PREFIX) === 0).map((g) => g.groupId);
  };

  mine().forEach((id) => {
    const res = client.one(
      Object.assign(kindOf('DELETE /posts/<id>'), { method: 'DELETE', path: '/posts/' + id, token: session.token, expect: [204, 404] }),
    );
    if (res.status === 204) result.deletedPosts++;
    else if (res.status !== 404) result.errors++;
  });
  groups().forEach((id) => {
    const res = client.one(
      Object.assign(kindOf('DELETE /watch-groups/<id>'), { method: 'DELETE', path: '/watch-groups/' + id, token: session.token, expect: [204, 404] }),
    );
    if (res.status === 204) result.deletedGroups++;
    else if (res.status !== 404) result.errors++;
  });
  result.remainingPosts = mine().length;
  result.remainingGroups = groups().length;
  return result;
}

export function reportCleanup(results) {
  const sum = (key) => results.reduce((n, r) => n + r[key], 0);
  console.log(
    '[loadtest] 정리: 글 ' + sum('deletedPosts') + '건·관찰 그룹 ' + sum('deletedGroups') + '건 삭제, ' +
      '남은 [LOAD] 글 ' + sum('remainingPosts') + '건·관찰 그룹 ' + sum('remainingGroups') + '건, 정리 중 오류 ' + sum('errors') + '건',
  );
}
