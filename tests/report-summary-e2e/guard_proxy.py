"""외부 호출 감시 프록시(127.0.0.1 전용).

들어오는 모든 요청(CONNECT 포함)을 대상 호스트와 함께 로그 파일에 한 줄씩 기록하고 403으로 끊는다.
HTTP(S)_PROXY·ANTHROPIC_BASE_URL·JVM 프록시 설정을 여기로 돌려 실제 외부 API 호출이 나가지 못하게 한다.

사용: python guard_proxy.py <listen_port> <log_file>
- 시작하면 로그 파일을 만든다(없으면). 로그 파일이 없다는 것은 이 프록시가 떠 있지 않았다는 뜻이다.
- run_e2e_summary_link.py 는 기동 직후 자체 점검 요청(SELFTEST_PATH)을 한 번 보내, 이 프록시가 실제로
  요청을 기록하고 403을 돌려주는지 확인한다. 그 한 줄을 뺀 나머지 기록이 0줄이어야 외부 호출 0건으로 본다.
"""
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SELFTEST_PATH = "/__inksight_e2e_guard_selftest__"


def main(argv):
    if len(argv) != 3:
        print("사용: python guard_proxy.py <listen_port> <log_file>", file=sys.stderr)
        return 2
    port, log = int(argv[1]), Path(argv[2])
    lock = threading.Lock()

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def _hit(self):
            with lock:
                with log.open("a", encoding="utf-8") as f:
                    f.write(f"{time.strftime('%H:%M:%S')} {self.command} {self.path} host={self.headers.get('Host')}\n")
            self.send_response(403)
            self.send_header("Content-Length", "0")
            self.end_headers()

        do_GET = do_POST = do_PUT = do_DELETE = do_CONNECT = do_HEAD = do_PATCH = do_OPTIONS = _hit

    server = ThreadingHTTPServer(("127.0.0.1", port), H)  # 포트를 못 잡으면 여기서 예외로 끝난다
    log.parent.mkdir(parents=True, exist_ok=True)
    log.touch()
    server.serve_forever()
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
