"""로컬 OpenAI Responses API 흉내(127.0.0.1 전용). 실제 OpenAI는 부르지 않는다.

사용: python openai_stub.py <listen_port> <work_dir>
<work_dir>/stub_mode.json 으로 응답 근거를 정한다.
  {"pick": ["core.R", "core.EB.left"], "override": {"core.R": 1}}
  - pick: 사용자 프롬프트의 [구조적 요약표] JSON에서 꺼낼 지표 경로(점 경로)
  - override: 그 경로의 값을 강제로 바꿔 넣음(과거 값·잘못된 값 시험)
요청 수는 stub_count.txt 에 누적한다. 요청 본문(합성 요약표)은 stub_last_prompt.txt 에 남긴다(합성 데이터만 다룸).
"""
import json
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

if len(sys.argv) != 3:
    sys.exit("사용: python openai_stub.py <listen_port> <work_dir>  (work_dir = stub_mode.json·stub_count.txt를 둘 실행 폴더)")
HERE = Path(sys.argv[2])
LOCK = threading.Lock()
MISSING = object()


def bump():
    with LOCK:
        p = HERE / "stub_count.txt"
        n = int(p.read_text() or 0) if p.exists() else 0
        p.write_text(str(n + 1))


def resolve(summary, path):
    # 키에 '.'이 없는 전제(요약표 키 중 점이 있는 것은 없음)
    cur = summary
    for part in path.split("."):
        if isinstance(cur, dict) and part in cur:
            cur = cur[part]
        else:
            return MISSING
    return cur


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, code, obj):
        b = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        bump()
        user = body["input"] if isinstance(body["input"], str) else json.dumps(body["input"], ensure_ascii=False)
        if not isinstance(body["input"], str):
            # 메시지 배열 형태면 user 내용을 꺼낸다
            for m in body["input"]:
                if m.get("role") == "user":
                    c = m.get("content")
                    user = c if isinstance(c, str) else "".join(x.get("text", "") for x in c)
        (HERE / "stub_last_prompt.txt").write_text(user, encoding="utf-8")
        _, _, rest = user.partition("[구조적 요약표]\n")
        summary, _ = json.JSONDecoder().raw_decode(rest.lstrip())
        mode = json.loads((HERE / "stub_mode.json").read_text(encoding="utf-8"))
        if mode.get("fail"):
            self.send(500, {"error": {"message": "stub failure", "type": "server_error"}})
            return
        scores = []
        for path in mode["pick"]:
            v = resolve(summary, path)
            if path in mode.get("override", {}):
                v = mode["override"][path]
            if v is MISSING:
                v = None
            scores.append({"name": path, "value": v})
        text = json.dumps({"content": "LINK-STUB 합성 보고서 본문. " + ", ".join(f"{s['name']}={s['value']}" for s in scores),
                           "evidenceScores": [{"section": "합성 근거", "scores": scores}]}, ensure_ascii=False)
        self.send(200, {
            "id": "resp_stub", "object": "response", "created_at": int(time.time()), "status": "completed",
            "model": body.get("model"), "output": [{
                "type": "message", "id": "msg_stub", "status": "completed", "role": "assistant",
                "content": [{"type": "output_text", "text": text, "annotations": []}]}],
            "parallel_tool_calls": False, "tool_choice": "auto", "tools": [],
            "usage": {"input_tokens": 100, "output_tokens": 20, "total_tokens": 120,
                      "input_tokens_details": {"cached_tokens": 0},
                      "output_tokens_details": {"reasoning_tokens": 0}},
        })


if __name__ == "__main__":
    (HERE / "stub_count.txt").write_text("0")
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
