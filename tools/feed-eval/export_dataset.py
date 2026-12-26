#!/usr/bin/env python3
"""Xuất dữ liệu thật để chạy thí nghiệm trọng số bảng tin (FeedWeightExperimentTest).

Chỉ ĐỌC (SELECT). Ghi ra một tệp JSON gồm bài viết, tương tác (thích / bình luận / chia sẻ), quan hệ bạn bè,
theo dõi, thành viên nhóm và vector nhúng. KHÔNG xuất nội dung bài viết. Tệp kết quả chứa ID người dùng nên
KHÔNG commit (đã có trong .gitignore của thư mục này).

Cách dùng:  python export_dataset.py [đường_dẫn_đầu_ra]    (mặc định feed_eval_data.json cạnh script)
Cấu hình:   đọc AIVEN_DB_HOST/PORT/USERNAME/PASSWORD từ ../../.env ; PSQL=đường dẫn psql nếu không có trong PATH.
"""
import json, os, subprocess, sys, time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name('feed_eval_data.json')
ENV = {}
for line in open(ROOT / '.env', encoding='utf-8'):
    if '=' in line and not line.lstrip().startswith('#'):
        k, v = line.split('=', 1); ENV[k.strip()] = v.strip()
PSQL = os.environ.get('PSQL', 'psql')
os.environ.update(PGPASSWORD=ENV['AIVEN_DB_PASSWORD'], PGSSLMODE='require', PGCONNECT_TIMEOUT='30',
                  PGHOST=ENV['AIVEN_DB_HOST'], PGPORT=ENV['AIVEN_DB_PORT'], PGUSER=ENV['AIVEN_DB_USERNAME'],
                  PGCLIENTENCODING='UTF8')


def rows(db, q):
    for _ in range(40):  # Aiven đôi khi hết khe kết nối: thử lại
        r = subprocess.run([PSQL, '-d', db, '-At', '-F', '\x1f', '-c', q], capture_output=True, text=True,
                           encoding='utf-8', errors='replace')
        if 'remaining connection slots' in r.stderr:
            time.sleep(8); continue
        if r.returncode:
            sys.exit(r.stderr[-400:])
        return [l.split('\x1f') for l in r.stdout.split('\n') if l.strip()]
    sys.exit('khong lay duoc ket noi')


posts = rows('post_db', """select p.id, p.author_id, to_char(p.created_at,'YYYY-MM-DD"T"HH24:MI:SS.US'), coalesce(p.group_id::text,''),
  p.privacy, p.is_pinned, coalesce(p.original_post_id::text,''), coalesce(length(p.content),0),
  exists(select 1 from post_media m where m.post_id=p.id)
  from posts p where p.is_deleted=false and p.status='PUBLISHED' and p.is_archived=false order by p.created_at""")
reactions = rows('post_db', "select user_id, post_id, to_char(created_at,'YYYY-MM-DD\"T\"HH24:MI:SS.US') from reactions where is_deleted=false")
comments = rows('post_db', "select author_id, post_id, to_char(created_at,'YYYY-MM-DD\"T\"HH24:MI:SS.US') from comments where is_deleted=false")
emb = {a: [round(float(x), 5) for x in b.strip('[]').split(',')]
       for a, b in rows('post_db', "select post_id, embedding::text from post_embeddings")}
conns = rows('user_db', """select requester_id, target_id, type, to_char(coalesce(updated_at,created_at),'YYYY-MM-DD"T"HH24:MI:SS.US')
  from user_connections where is_deleted=false and status='ACCEPTED'""")
members = rows('user_db', """select group_id, user_id, to_char(joined_at,'YYYY-MM-DD"T"HH24:MI:SS.US') from group_members
  where status='APPROVED' and joined_at is not null""")
pubgroups = [r[0] for r in rows('user_db', "select id from groups where is_deleted=false and privacy='PUBLIC'")]

data = {
    'posts': [{'id': a, 'author': b, 'at': c, 'group': d or None, 'privacy': e, 'pinned': f == 't',
               'original': g or None, 'length': int(h), 'media': i == 't', 'vec': emb.get(a)}
              for a, b, c, d, e, f, g, h, i in posts],
    'reactions': [{'user': a, 'post': b, 'at': c} for a, b, c in reactions],
    'comments': [{'user': a, 'post': b, 'at': c} for a, b, c in comments],
    'connections': [{'a': a, 'b': b, 'type': t, 'at': c} for a, b, t, c in conns],
    'members': [{'group': a, 'user': b, 'at': c} for a, b, c in members],
    'publicGroups': pubgroups,
}
json.dump(data, open(OUT, 'w'), separators=(',', ':'))
print({k: len(v) for k, v in data.items()}, '->', OUT)
