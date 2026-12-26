// Đối chiếu bản JavaScript của trang demo với mã Java thật: node verify_demo.js build/demo_data.json build/verify.json
const fs = require('fs'), core = require('./demo_core.js');
const D = core.load(JSON.parse(fs.readFileSync(process.argv[2], 'utf8')));
const ver = JSON.parse(fs.readFileSync(process.argv[3], 'utf8'));
let worst = 0, mismatched = 0, total = 0;
ver.sets.forEach((s, k) => {
  const w = core.toW(s.w);
  D.cases.forEach((cs, i) => {
    const m = core.metrics(cs, core.rankFull(cs, w, D));
    const d = Math.max(Math.abs(m[0] - s.ndcg[i]), Math.abs(m[1] - s.recall[i]));
    worst = Math.max(worst, d); total++; if (d > 1e-9) mismatched++;
  });
});
console.log(`so ${ver.sets.length} bộ trọng số x ${D.cases.length} ca = ${total} phép; lệch > 1e-9: ${mismatched}; lệch lớn nhất: ${worst.toExponential(2)}`);
process.exit(mismatched === 0 ? 0 : 1);
