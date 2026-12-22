// 시험이 중간에 멈춘 경우를 위한 단독 정리. 부하 계정 자신의 [LOAD] 글과 [LOAD] 관찰 그룹만 지운다.
//   k6 run -e BASE_URL=http://localhost:8080 -e LOAD_ACCOUNTS_FILE=loadtest/accounts.local.json loadtest/cleanup.js
import { resolveTarget, settings, loadAccounts } from './lib/config.js';
import { makeClient } from './lib/api.js';
import { loginAll, cleanupSession, reportCleanup } from './lib/data.js';

const target = resolveTarget();
const cfg = settings();
if (cfg.accountsFile === undefined) {
  throw new Error('\n[loadtest] LOAD_ACCOUNTS_FILE이 없습니다. 정리할 계정을 알려 주세요.\n');
}
const accounts = loadAccounts(cfg.accountsFile);
const client = makeClient(target.baseUrl);

export const options = { vus: 1, iterations: 1, userAgent: 'agrihungry-loadtest-k6/1' };

export default function () {
  const sessions = loginAll(client, accounts);
  reportCleanup(sessions.map((s) => cleanupSession(client, s)));
}
