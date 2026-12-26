#!/usr/bin/env python3
"""Ghép trang demo một tệp: python build_demo.py  ->  feed_weight_demo.html (mở bằng trình duyệt, không cần server hay CSDL).

Cần: build/demo_data.json (xuất bằng FeedWeightExperimentTest#exportDemoData), ../report/feed_weight_report.md, ../WEIGHT_RATIONALE.md.
"""
import json
from pathlib import Path

here = Path(__file__).resolve().parent


def js(s):  # nhúng an toàn trong thẻ <script>
    return s.replace('</', '<\\/')


html = (here / 'demo_template.html').read_text(encoding='utf-8')
html = (html.replace('/*DATA*/', js((here / 'build' / 'demo_data.json').read_text(encoding='utf-8')))
        .replace('/*REPORT*/', js(json.dumps((here.parent / 'report' / 'feed_weight_report.md').read_text(encoding='utf-8'), ensure_ascii=False)))
        .replace('/*RATIONALE*/', js(json.dumps((here.parent / 'WEIGHT_RATIONALE.md').read_text(encoding='utf-8'), ensure_ascii=False)))
        .replace('/*CORE*/', js((here / 'demo_core.js').read_text(encoding='utf-8'))))
out = here / 'feed_weight_demo.html'
out.write_text(html, encoding='utf-8')
print(out, round(out.stat().st_size / 1e6, 2), 'MB')
