// Lõi chấm điểm của trang demo: bản JavaScript của PostRelevanceScorer.relevance + MmrReranker + RankingMetrics.
// Được kiểm chứng với mã Java thật bằng verify_demo.js (cùng ca, cùng trọng số, so NDCG@10 từng ca).
(function (root) {
  'use strict';
  var NAMES = null;            // thứ tự tham số, đặt từ dữ liệu
  var POOL = 120, LIST = 50, K = 10;

  // Cột của một ứng viên: [post, author, age, likes, comments, shares, media, len, friend, follow, group, inter, pinned, cf, content, grade]
  function parts(c, w) {
    var aff = 0, p = { friend: 0, following: 0, group: 0, history: 0, cf: 0, content: 0 };
    if (c[8]) p.friend = w.friend; else if (c[9]) p.following = w.following;
    if (c[10]) p.group = w.memberGroup;
    p.history = Math.min(w.interactionCap, w.interactionCoef * Math.log(1 + Math.max(0, c[11])));
    if (c[13] > 0) p.cf = w.cfWeight * Math.min(1, c[13]);
    if (c[14] > 0) p.content = w.contentWeight * Math.min(1, c[14]);
    aff = p.friend + p.following + p.group + p.history + p.cf + p.content;
    var eng = Math.log(1 + Math.max(0, c[3]) + 2 * Math.max(0, c[4]) + 3 * Math.max(0, c[5]));
    var quality = 1 + (c[6] ? w.mediaBonus : 0) + (c[7] > 200 ? w.longTextBonus : 0);
    var fresh = Math.pow(0.5, Math.max(0, c[2]) / w.halfLifeHours);
    var decay = w.freshnessFloor + (1 - w.freshnessFloor) * fresh;
    var base = aff + w.engagementCoef * eng + w.baseConstant;
    var score = base * decay * quality;
    if (c[12]) score *= 1.1;
    p.engagement = w.engagementCoef * eng; p.base = w.baseConstant; p.decay = decay; p.quality = quality; p.score = score;
    return p;
  }

  function score(c, w) { return parts(c, w).score; }

  function toW(arr) { var w = {}; for (var i = 0; i < NAMES.length; i++) w[NAMES[i]] = arr[i]; return w; }

  function authorRed(k) { return k <= 0 ? 0 : Math.min(1, 0.25 + 0.25 * k); }

  // items: [{i (chỉ số ứng viên), p (bài), a (tác giả), s (điểm)}] đã sắp giảm dần theo điểm
  function mmr(items, lam, limit, D) {
    var n = items.length;
    lam = Math.min(1, Math.max(0, lam));
    var maxScore = 0, i, j;
    for (i = 0; i < n; i++) maxScore = Math.max(maxScore, items[i].s);
    var rel = new Array(n), withVec = 0;
    for (i = 0; i < n; i++) { rel[i] = maxScore > 0 ? Math.max(0, items[i].s) / maxScore : 0; if (D.hasVec[items[i].p]) withVec++; }
    var floor = 0.60;
    if (withVec >= 3) {
      var sum = 0, cnt = 0;
      for (i = 0; i < n; i++) { if (!D.hasVec[items[i].p]) continue;
        for (j = i + 1; j < n; j++) { if (!D.hasVec[items[j].p]) continue; sum += D.cos[items[i].p * D.m + items[j].p]; cnt++; } }
      floor = cnt === 0 ? 0.60 : sum / cnt;
    }
    floor = Math.min(0.95, Math.max(0, floor));
    var maxSim = new Array(n).fill(0), picked = new Array(n).fill(false), per = {}, out = [];
    while (out.length < limit && out.length < n) {
      var last1 = out.length >= 1 ? out[out.length - 1].a : null, last2 = out.length >= 2 ? out[out.length - 2].a : null;
      var best = -1, bestV = -Infinity;
      for (i = 0; i < n; i++) {
        if (picked[i]) continue;
        var it = items[i], k = per[it.a] || 0;
        var red = Math.max(maxSim[i], authorRed(k));
        if (it.a === last1 && it.a === last2) red = Math.max(red, 0.90);
        var v = lam * rel[i] - (1 - lam) * red;
        if (v > bestV) { bestV = v; best = i; }
      }
      picked[best] = true; var ch = items[best]; out.push(ch); per[ch.a] = (per[ch.a] || 0) + 1;
      if (D.hasVec[ch.p]) {
        for (i = 0; i < n; i++) {
          if (picked[i] || !D.hasVec[items[i].p]) continue;
          var sim = Math.min(1, Math.max(0, (D.cos[ch.p * D.m + items[i].p] - floor) / (1 - floor)));
          if (sim > maxSim[i]) maxSim[i] = sim;
        }
      }
    }
    return out;
  }

  // Xếp hạng đầy đủ như hệ thống thật: chấm điểm, MMR cho 120 bài đầu. Trả về mảng {i, p, a, s} theo thứ tự hiển thị.
  function rankFull(cs, w, D) {
    var items = cs.c.map(function (c, i) { return { i: i, p: c[0], a: c[1], s: score(c, w) }; });
    items.sort(function (x, y) { return y.s - x.s; });
    return mmr(items.slice(0, Math.min(items.length, POOL)), w.mmrLambda, LIST, D);
  }

  function rankSimple(cs, keyFn) {
    var items = cs.c.map(function (c, i) { return { i: i, p: c[0], a: c[1], s: keyFn(c) }; });
    items.sort(function (x, y) { return y.s - x.s; });
    return items.slice(0, LIST);
  }

  function log2(x) { return Math.log(x) / Math.log(2); }

  // Trả về [NDCG@10, Recall@10, HitRate@10, MRR]
  function metrics(cs, ranked) {
    var grades = cs.c.map(function (c) { return c[15]; }), rel = grades.filter(function (g) { return g > 0; });
    var dcg = 0, hits = 0, rr = 0, i;
    for (i = 0; i < Math.min(K, ranked.length); i++) {
      var g = grades[ranked[i].i];
      dcg += (Math.pow(2, g) - 1) / log2(i + 2);
      if (g > 0) hits++;
    }
    for (i = 0; i < ranked.length; i++) if (grades[ranked[i].i] > 0) { rr = 1 / (i + 1); break; }
    var ideal = rel.slice().sort(function (a, b) { return b - a; }), idcg = 0;
    for (i = 0; i < Math.min(K, ideal.length); i++) idcg += (Math.pow(2, ideal[i]) - 1) / log2(i + 2);
    return [idcg === 0 ? 0 : dcg / idcg, rel.length === 0 ? 0 : hits / rel.length, hits > 0 ? 1 : 0, rr];
  }

  function evalAll(D, rankFn) { return D.cases.map(function (cs) { return metrics(cs, rankFn(cs)); }); }

  function mean(a) { var s = 0; for (var i = 0; i < a.length; i++) s += a[i]; return a.length ? s / a.length : 0; }
  function col(m, j) { return m.map(function (r) { return r[j]; }); }

  function rng(seed) { var a = seed >>> 0; return function () { a = (a + 0x6D2B79F5) >>> 0; var t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }

  // Bootstrap theo cụm: rút lại NGƯỜI DÙNG có hoàn lại. values theo từng ca; trả {mean, lo, hi, sig}
  function bootstrap(D, values, reps, seed) {
    var byUser = {}, u;
    for (var i = 0; i < values.length; i++) { u = D.cases[i].u; (byUser[u] = byUser[u] || [0, 0]); byUser[u][0] += values[i]; byUser[u][1]++; }
    var users = Object.keys(byUser).map(function (k) { return byUser[k]; }), tot = 0, n = 0;
    users.forEach(function (x) { tot += x[0]; n += x[1]; });
    var r = rng(seed), boots = [];
    for (var b = 0; b < reps; b++) {
      var s = 0, m = 0;
      for (var k = 0; k < users.length; k++) { var x = users[Math.floor(r() * users.length)]; s += x[0]; m += x[1]; }
      boots.push(m === 0 ? 0 : s / m);
    }
    boots.sort(function (a, b) { return a - b; });
    var lo = boots[Math.floor(0.025 * reps)], hi = boots[Math.min(reps - 1, Math.floor(0.975 * reps))];
    return { mean: n ? tot / n : 0, lo: lo, hi: hi, sig: lo > 0 || hi < 0 };
  }

  function diffCI(D, a, b, reps, seed) { return bootstrap(D, b.map(function (x, i) { return x - a[i]; }), reps, seed); }

  function load(raw) {
    var bin = typeof atob === 'function' ? atob(raw.cos) : Buffer.from(raw.cos, 'base64').toString('binary');
    var bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    NAMES = raw.names;
    return { names: raw.names, defaults: raw.defaults, hasVec: raw.hasVec, m: raw.posts, cos: new Float64Array(bytes.buffer), cases: raw.cases };
  }

  var api = { load: load, toW: toW, parts: parts, score: score, rankFull: rankFull, rankSimple: rankSimple, metrics: metrics,
              evalAll: evalAll, mean: mean, col: col, bootstrap: bootstrap, diffCI: diffCI, rng: rng };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.FeedCore = api;
})(typeof window !== 'undefined' ? window : globalThis);
