// 화면 한 번에 나가는 요청 묶음(http.batch)과 세 가지 사용자 흐름.
// 요청 목록은 운영 화면이 실제로 보내는 요청을 따른다(loadtest/README.md "시험하는 흐름").
import { sleep } from 'k6';
import exec from 'k6/execution';
import { json } from './api.js';
import { LOAD_PREFIX } from './data.js';

const PERIOD_MONTHS = [1, 3, 6, 12];

function pick(list) {
  return list[Math.floor(Math.random() * list.length)];
}

function think() {
  sleep(1 + Math.random() * 4); // 화면 사이 1~5초
}

function ymd(date) {
  return date.toISOString().slice(0, 10);
}

/** KST 기준 오늘에서 월 단위로 옮긴 날짜(YYYY-MM-DD). */
function shiftMonths(months) {
  const d = new Date(Date.now() + 9 * 3600 * 1000);
  d.setUTCMonth(d.getUTCMonth() + months);
  return ymd(d);
}

function kstToday(plusDays) {
  const d = new Date(Date.now() + 9 * 3600 * 1000 + (plusDays || 0) * 86400 * 1000);
  return ymd(d);
}

function q(value) {
  return encodeURIComponent(value);
}

function randomPage(data) {
  return 1 + Math.floor(Math.random() * data.postPages);
}

// ---- 화면 묶음 -------------------------------------------------------------------------------

/** 어느 화면이든 처음 열 때. 비로그인은 쿠키가 없어 refresh가 거절된다(예상된 응답). */
function open(ctx) {
  const specs = [];
  if (ctx.session) {
    specs.push({ method: 'GET', path: '/members/me', name: 'GET /members/me', token: ctx.session.token });
    specs.push({ method: 'GET', path: '/notifications/unread-count', name: 'GET /notifications/unread-count', token: ctx.session.token });
  } else {
    const headers = ctx.cfg.frontOrigin ? { Origin: ctx.cfg.frontOrigin } : {};
    specs.push({ method: 'POST', path: '/auth/refresh', name: 'POST /auth/refresh no cookie', json: {}, headers: headers, expect: [401, 403] });
  }
  specs.push({ method: 'GET', path: '/subscription/plan', name: 'GET /subscription/plan' });
  ctx.client.batch(specs);
}

function priceSpecs(ctx, combo, months) {
  if (!combo) {
    return [{ method: 'GET', path: '/price-regions', name: 'GET /price-regions' }];
  }
  const token = ctx.session ? ctx.session.token : undefined;
  return [
    { method: 'GET', path: '/price-regions', name: 'GET /price-regions', token: token },
    { method: 'GET', path: '/items?region=' + q(combo.region), name: 'GET /items', token: token },
    { method: 'GET', path: '/prices/latest?region=' + q(combo.region), name: 'GET /prices/latest', token: token },
    {
      method: 'GET',
      path: '/prices?itemId=' + combo.itemId + '&region=' + q(combo.region) + '&from=' + shiftMonths(-months) + '&to=' + kstToday(0),
      name: 'GET /prices',
      token: token,
    },
    {
      method: 'GET',
      path: '/price-predictions?itemId=' + combo.itemId + '&region=' + q(combo.region) + '&from=' + kstToday(0) + '&to=' + kstToday(28),
      name: 'GET /price-predictions',
      token: token,
    },
  ];
}

function postsList(ctx, page) {
  return { method: 'GET', path: '/posts?page=' + page + '&size=20', name: 'GET /posts', token: ctx.session ? ctx.session.token : undefined };
}

function home(ctx) {
  const specs = priceSpecs(ctx, pick(ctx.data.combos), pick(PERIOD_MONTHS)).concat([postsList(ctx, 1)]);
  if (ctx.session) {
    specs.push({ method: 'GET', path: '/members/me/challenges?page=1&size=10', name: 'GET /members/me/challenges', token: ctx.session.token });
  }
  const res = ctx.client.batch(specs);
  fetchImages(ctx, res[res.length - (ctx.session ? 2 : 1)]);
}

function prices(ctx) {
  const combo = pick(ctx.data.combos);
  const specs = priceSpecs(ctx, combo, pick(PERIOD_MONTHS));
  if (combo) {
    specs.push({ method: 'GET', path: '/posts?itemId=' + combo.itemId + '&page=1&size=20', name: 'GET /posts by item', token: ctx.session ? ctx.session.token : undefined });
  }
  ctx.client.batch(specs);
}

function board(ctx) {
  const res = ctx.client.batch([
    postsList(ctx, randomPage(ctx.data)),
    { method: 'GET', path: '/items', name: 'GET /items', token: ctx.session ? ctx.session.token : undefined },
  ]);
  fetchImages(ctx, res[0]);
}

function postDetail(ctx, postId) {
  if (postId === undefined) {
    return;
  }
  const token = ctx.session ? ctx.session.token : undefined;
  ctx.client.batch([
    { method: 'GET', path: '/posts/' + postId, name: 'GET /posts/<id>', token: token },
    { method: 'GET', path: '/posts/' + postId + '/comments?page=1&size=20', name: 'GET /posts/<id>/comments', token: token },
  ]);
}

function watch(ctx) {
  const res = ctx.client.one({ method: 'GET', path: '/watch-groups', name: 'GET /watch-groups', token: ctx.session.token });
  const body = json(res);
  if (body && Array.isArray(body.groups) && body.groups.length > 0) {
    think();
    const group = pick(body.groups);
    ctx.client.one({ method: 'GET', path: '/watch-groups/' + group.groupId, name: 'GET /watch-groups/<id>', token: ctx.session.token });
  }
}

function notifications(ctx) {
  ctx.client.one({ method: 'GET', path: '/notifications?size=20', name: 'GET /notifications', token: ctx.session.token });
}

function profile(ctx) {
  ctx.client.batch([
    { method: 'GET', path: '/members/me', name: 'GET /members/me', token: ctx.session.token },
    { method: 'GET', path: '/members/' + ctx.session.memberId + '/posts?page=1&size=20', name: 'GET /members/<id>/posts', token: ctx.session.token },
    { method: 'GET', path: '/subscription', name: 'GET /subscription', token: ctx.session.token },
  ]);
}

// ---- 이미지(IMAGES_ENABLED=1일 때만) ---------------------------------------------------------
// 이미지 응답은 매 요청 DB 확인 뒤 저장소(운영은 R2 비공개 버킷)를 읽는다. 그래서 기본은 보내지 않는다.
// 응답이 알려 준 URL의 경로만 쓰고 주소는 BASE_URL로 바꾼다(다른 서버로는 가지 않는다).
const IMAGE_PATH = /^\/api\/v1\/(profile-images|post-images|challenge-images)\//;

function imagePath(url) {
  if (typeof url !== 'string') return null;
  const m = /^https?:\/\/[^\/]+(\/[^?#]*)/i.exec(url);
  const path = m ? m[1] : url.charAt(0) === '/' ? url.split(/[?#]/)[0] : null;
  return path && IMAGE_PATH.test(path) ? path : null;
}

function fetchImages(ctx, listRes) {
  if (!ctx.cfg.imagesEnabled) return;
  const body = json(listRes);
  if (!body || !Array.isArray(body.content)) return;
  const specs = [];
  body.content.slice(0, 6).forEach((p) => {
    const post = imagePath(p.thumbnailUrl);
    if (post) specs.push({ method: 'GET', url: ctx.client.baseUrl + post, name: 'GET image post', expect: [200, 304], headers: { Accept: 'image/*' } });
    const prof = p.author ? imagePath(p.author.profileImageUrl) : null;
    if (prof) specs.push({ method: 'GET', url: ctx.client.baseUrl + prof, name: 'GET image profile', expect: [200, 304], headers: { Accept: 'image/*' } });
  });
  if (specs.length > 0) ctx.client.batch(specs);
}

// ---- 흐름 ------------------------------------------------------------------------------------

/** 비로그인 둘러보기: 처음 열기 → 홈 → 가격 → 게시판 목록 → 글 상세. */
export function anonymousFlow(ctx) {
  open(ctx); think();
  home(ctx); think();
  prices(ctx); think();
  board(ctx); think();
  postDetail(ctx, pick(ctx.data.postIds));
}

/** 로그인 회원 조회: 홈 → 출하 지켜보기 목록·상세 → 알림 → 게시판 → 글 상세 → 프로필. */
export function memberFlow(ctx) {
  open(ctx); think();
  home(ctx); think();
  watch(ctx); think();
  notifications(ctx); think();
  board(ctx); think();
  postDetail(ctx, pick(ctx.data.postIds)); think();
  profile(ctx);
}

/**
 * 쓰는 회원: 글 상세 → 좋아요 누르고 취소 → 댓글 작성. 열 번에 한 번쯤 글 작성, 관찰 항목 추가 뒤 삭제.
 * 쓰기 대상은 setup()이 만든 [LOAD] 글과 자기 계정의 [LOAD] 관찰 그룹뿐이다.
 */
export function writerFlow(ctx) {
  const posts = ctx.data.loadPostIds;
  const n = exec.scenario.iterationInTest;
  // 같은 (계정, 글) 짝이 겹치지 않게 반복 번호로 나눈다(계정은 호출한 쪽이 n % 계정 수로 골랐다). 그래도 겹치면 409·404는 충돌로 따로 센다.
  const target = posts[Math.floor(n / ctx.accountCount) % posts.length];
  postDetail(ctx, target); think();

  const token = ctx.session.token;
  const liked = ctx.client.one({ method: 'POST', path: '/posts/' + target + '/likes', name: 'POST /posts/<id>/likes', token: token, expect: [201], conflict: [409] });
  think();
  if (liked.status === 201) {
    ctx.client.one({ method: 'DELETE', path: '/posts/' + target + '/likes', name: 'DELETE /posts/<id>/likes', token: token, expect: [204], conflict: [404] });
    think();
  }
  ctx.client.one({ method: 'POST', path: '/posts/' + target + '/comments', name: 'POST /posts/<id>/comments', token: token, expect: [201], json: { content: LOAD_PREFIX + ' 부하 시험 댓글' } });

  if (Math.random() < 1 / ctx.cfg.createEvery) {
    think();
    ctx.client.one({
      method: 'POST', path: '/posts', name: 'POST /posts', token: token, expect: [201],
      json: { category: 'FREE', title: LOAD_PREFIX + ' ' + ctx.data.runId + ' iter ' + n, content: '부하 시험이 만든 글입니다. 시험이 끝나면 지워집니다.' },
    });
    const combo = pick(ctx.data.combos);
    if (combo && ctx.session.groupId) {
      think();
      const added = ctx.client.one({
        method: 'POST', path: '/watch-groups/' + ctx.session.groupId + '/items', name: 'POST /watch-groups/<id>/items', token: token, expect: [201], conflict: [409],
        // 출하일은 반복 번호로 나눠 같은 그룹 안에서 겹치지 않게 한다(그룹당 항목 한도 30개).
        json: { regionCode: combo.region, itemId: combo.itemId, shipDate: kstToday(1 + (n % 300)), label: 'load' },
      });
      const item = added.status === 201 ? json(added) : null;
      if (item && typeof item.watchItemId === 'number') {
        ctx.client.one({
          method: 'DELETE', path: '/watch-groups/' + ctx.session.groupId + '/items/' + item.watchItemId,
          name: 'DELETE /watch-groups/<id>/items/<id>', token: token, expect: [204],
        });
      }
    }
  }
}
