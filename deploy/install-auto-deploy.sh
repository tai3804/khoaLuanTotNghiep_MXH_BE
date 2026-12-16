#!/usr/bin/env bash
# Chạy một lần trên máy chủ, trong thư mục đã git clone:  bash deploy/install-auto-deploy.sh
# Xem log:  journalctl -u be-deploy -f        Tắt:  sudo systemctl disable --now be-deploy.timer
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)

sudo tee /etc/systemd/system/be-deploy.service >/dev/null <<EOF
[Unit]
Description=Trien khai backend khi main co commit moi
After=docker.service network-online.target
Wants=network-online.target

[Service]
Type=oneshot
User=$USER
SupplementaryGroups=docker
WorkingDirectory=$repo
ExecStart=/usr/bin/bash $repo/deploy/auto-deploy.sh
TimeoutStartSec=1h
EOF

sudo tee /etc/systemd/system/be-deploy.timer >/dev/null <<EOF
[Unit]
Description=Kiem tra main moi 2 phut

[Timer]
OnBootSec=1min
OnUnitInactiveSec=2min

[Install]
WantedBy=timers.target
EOF

sudo systemctl daemon-reload
sudo systemctl enable --now be-deploy.timer
systemctl list-timers be-deploy.timer --no-pager
