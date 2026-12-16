#!/usr/bin/env bash
# Cài lần đầu trên máy Ubuntu mới: git clone repo, chép file .env vào, rồi  bash deploy/setup.sh
# Sau đó bật tự triển khai:  bash deploy/install-auto-deploy.sh
set -euo pipefail
cd "$(dirname "$0")/.."

command -v docker >/dev/null || curl -fsSL https://get.docker.com | sudo sh

# Đệm bộ nhớ để build Maven và chạy 12 service không bị tắt ngang trên máy 8 GB.
if [ ! -f /swapfile ]; then
  sudo fallocate -l 4G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
  echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab >/dev/null
fi

dc() { sudo docker compose -f docker-compose.yaml -f deploy/docker-compose.deploy.yaml "$@"; }

# Build lần lượt từng service để không hết RAM.
for s in $(dc config --services); do dc build "$s" </dev/null; done
dc up -d
dc ps
