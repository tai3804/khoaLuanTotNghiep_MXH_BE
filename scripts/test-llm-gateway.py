"""Thử cổng LLM (LLM_GATEWAY_*) bằng key trong .env của BE, không cần chạy service nào.

Chạy (từ thư mục khoaLuanTotNghiep_MXH_BE):
    python scripts/test-llm-gateway.py
    python scripts/test-llm-gateway.py gemini-4-neon        # thử thêm/đổi model

Mỗi model chỉ gửi một câu rất ngắn nên gần như không tốn credit. Key không bao giờ được in ra.
"""
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")

ENV_FILE = Path(__file__).resolve().parent.parent / ".env"


def read_env(path: Path) -> dict:
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        name, value = line.split("=", 1)
        values[name.strip()] = value.strip().strip('"').strip("'")
    return values


def endpoint(base: str) -> str:
    base = base.strip().rstrip("/")
    if base.endswith("/v1"):
        base = base[:-3]
    return base + "/v1/messages"


def main() -> int:
    if not ENV_FILE.exists():
        print(f"Không thấy {ENV_FILE}")
        return 2
    env = read_env(ENV_FILE)
    key = env.get("LLM_GATEWAY_API_KEY", "")
    if not key:
        print("LLM_GATEWAY_API_KEY đang trống hoặc bị comment trong .env -> cổng đang TẮT.")
        return 2

    url = endpoint(env.get("LLM_GATEWAY_URL", "https://1gw.gwai.cloud"))
    models = sys.argv[1:] or [
        env.get("LLM_GATEWAY_FAST_MODEL", "gemini-4-hydrogen"),
        env.get("LLM_GATEWAY_MODEL", "gemini-4-hydrogen"),
    ]
    models = list(dict.fromkeys(models))  # hai biến trùng model thì chỉ thử một lần
    print(f"Cổng: {url}")
    print(f"Key : có ({len(key)} ký tự, bắt đầu '{key[:7]}...')\n")

    ok = 0
    for model in models:
        body = json.dumps({
            "model": model,
            "max_tokens": 64,
            "messages": [{"role": "user", "content": "Trả lời đúng một từ: OK"}],
        }).encode("utf-8")
        request = urllib.request.Request(url, data=body, headers={
            "x-api-key": key,
            "anthropic-version": "2023-06-01",
            "content-type": "application/json",
            # Cloudflare phía trước cổng chặn User-Agent mặc định của Python (lỗi 1010)
            "user-agent": "kltn-ai-service-test/1.0",
        })
        started = time.time()
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                data = json.load(response)
            text = "".join(b.get("text", "") for b in data.get("content", []) if b.get("type") == "text").strip()
            print(f"[ OK ] {model:20} {time.time() - started:4.1f}s  trả lời: {text[:60]!r}  usage={data.get('usage')}")
            ok += 1
        except urllib.error.HTTPError as e:
            detail = e.read().decode("utf-8", "replace")[:160]
            hint = {
                401: "key sai hoặc đã bị thu hồi",
                403: "model này không được phép với key của bạn (đổi tên model) hoặc bị chặn",
                402: "hết credit",
                429: "gọi quá nhanh / hết hạn mức",
                503: "phía nguồn Gemini của shop đang lỗi -> nhắn shop",
            }.get(e.code, "")
            print(f"[FAIL] {model:20} {time.time() - started:4.1f}s  HTTP {e.code} {hint}\n         {detail}")
        except Exception as e:  # noqa: BLE001 - chỉ để báo lỗi mạng cho người dùng
            print(f"[FAIL] {model:20} lỗi mạng: {e}")

    print()
    if ok == len(models):
        print("=> CỔNG DÙNG ĐƯỢC. Khởi động lại ai-service, trong log sẽ thấy 'LLM gateway ENABLED'.")
        return 0
    if ok:
        print("=> Một phần model dùng được. Đặt LLM_GATEWAY_MODEL / LLM_GATEWAY_FAST_MODEL trong .env về các model [ OK ].")
        return 1
    print("=> CHƯA dùng được. ai-service vẫn chạy bình thường bằng Google (đường dự phòng).")
    return 1


if __name__ == "__main__":
    sys.exit(main())
