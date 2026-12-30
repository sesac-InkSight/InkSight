"""Spring → Python AI 서버 사이의 캡처 프록시(127.0.0.1 전용).

Spring의 AI_SERVER_URL을 여기로 돌려, Spring이 실제로 보낸 요청 본문을 <dir>/captured_NNN.json 에 저장하고
그대로 Python AI 서버로 넘긴 뒤 응답을 돌려준다. 다루는 데이터는 합성 검사뿐이다.
사용: python capture_proxy.py <listen_port> <upstream_port> <dir>
"""
import json
import sys
import threading
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

if len(sys.argv) != 4:
    sys.exit("사용: python capture_proxy.py <listen_port> <upstream_port> <dir>")
PORT, UP, DIR = int(sys.argv[1]), int(sys.argv[2]), Path(sys.argv[3])
DIR.mkdir(parents=True, exist_ok=True)
LOCK = threading.Lock()
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _forward(self):
        if "chunked" in (self.headers.get("Transfer-Encoding") or "").lower():
            # Java HttpClient 는 본문을 chunked 로 보낸다 → 직접 풀어서 읽는다
            raw = b""
            while True:
                size = int(self.rfile.readline().strip().split(b";")[0], 16)
                if size == 0:
                    self.rfile.readline()
                    break
                raw += self.rfile.read(size)
                self.rfile.readline()
        else:
            raw = self.rfile.read(int(self.headers.get("Content-Length", 0) or 0))
        with LOCK:
            n = len(list(DIR.glob("captured_*.json"))) + 1
            rec = {"method": self.command, "path": self.path,
                   "headers": {k: v for k, v in self.headers.items() if k.lower() not in ("x-internal-token",)},
                   "has_internal_token": "X-Internal-Token" in self.headers}
            try:
                rec["body"] = json.loads(raw.decode("utf-8")) if raw else None
            except ValueError:
                rec["body_raw"] = raw.decode("utf-8", "replace")
            (DIR / f"captured_{n:03d}.json").write_text(json.dumps(rec, ensure_ascii=False, indent=2), encoding="utf-8")
        req = urllib.request.Request(f"http://127.0.0.1:{UP}{self.path}", data=raw if raw else None, method=self.command)
        for k, v in self.headers.items():
            if k.lower() not in ("host", "content-length", "connection", "transfer-encoding"):
                req.add_header(k, v)
        try:
            res = OPENER.open(req, timeout=60)
            code, body, ctype = res.status, res.read(), res.headers.get("Content-Type", "application/json")
        except urllib.error.HTTPError as e:
            code, body, ctype = e.code, e.read(), e.headers.get("Content-Type", "application/json")
        with LOCK:
            (DIR / f"response_{n:03d}.json").write_text(
                json.dumps({"status": code, "body": body.decode("utf-8", "replace")}, ensure_ascii=False, indent=2),
                encoding="utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET = do_PUT = _forward


ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
