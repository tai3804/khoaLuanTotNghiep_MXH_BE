#!/usr/bin/env bash
# Tự triển khai: systemd timer gọi mỗi 2 phút (cài bằng deploy/install-auto-deploy.sh).
# Khi main có commit mới và CI trên GitHub đạt thì build lại rồi chạy. Build lỗi thì bản đang chạy được giữ nguyên.
#   bash deploy/auto-deploy.sh --force   # triển khai ngay, không chờ CI
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=tai3804/khoaLuanTotNghiep_MXH_BE

dc() { docker compose -f docker-compose.yaml -f deploy/docker-compose.deploy.yaml "$@"; }

# ok | failed | wait, theo lần chạy CI mới nhất của đúng commit này trên main
ci_state() {
  curl -fsS "https://api.github.com/repos/$REPO/actions/runs?branch=main&head_sha=$1" | python3 -c '
import json, sys
runs = json.load(sys.stdin)["workflow_runs"]
if not runs or runs[0]["status"] != "completed": print("wait")
else: print("ok" if runs[0]["conclusion"] == "success" else "failed")'
}

# Gói trong hàm để bash đọc hết script trước khi git reset ghi đè chính file này
main() {
  git fetch -q origin main
  new=$(git rev-parse origin/main)

  if [ "${1:-}" != "--force" ]; then
    if [ "$new" = "$(cat .deployed 2>/dev/null || true)" ] || [ "$new" = "$(cat .failed 2>/dev/null || true)" ]; then
      return 0
    fi
    case "$(ci_state "$new")" in
      ok) ;;
      failed) echo "CI lỗi ở ${new:0:7}, chưa triển khai (chạy lại job lỗi trên GitHub)"; return 0 ;;
      *) return 0 ;;
    esac
  fi

  echo "Triển khai ${new:0:7}"
  git reset -q --hard "$new"
  # Build lần lượt để không hết RAM; chưa đụng tới container đang chạy
  for s in $(dc config --services); do
    if ! dc build "$s" </dev/null; then
      echo "$new" > .failed
      echo "Build $s lỗi, giữ nguyên bản đang chạy"
      return 1
    fi
  done
  dc up -d
  echo "$new" > .deployed
  docker image prune -f >/dev/null
  docker builder prune -f --filter until=72h >/dev/null
  echo "Xong ${new:0:7}"
}

main "$@"
exit
