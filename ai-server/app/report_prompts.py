"""보고서 초안 프롬프트.

팀 규칙(app/prompts.py)을 따른다.
- 시스템 지시문은 버전 붙은 파일 prompts/report-v{N}.md에 둔다. 바꿀 때는 새 버전 파일을 만든다.
- 읽을 때 sha256 앞 12자리(fingerprint)를 함께 만든다. 같은 버전 번호인데 내용이 바뀐 일을 기록에서 잡으려고.
- 사용자 메시지(요약표를 넣는 부분)는 코드에서 만든다(app/coding.py user_message와 같은 방식).

팀 load_prompt는 파일 이름이 coding-v{N}.md로 정해져 있어 그대로 쓸 수 없다.
팀 저장소에 합칠 때 load_prompt가 파일 이름 앞부분을 받도록 바꾸면 이 파일의 load_report_prompt는 지운다.
"""
import hashlib
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

REPORT_PROMPT_VERSION = 1
# API 응답 promptVersion 칸에 그대로 나가는 값. 기존 "v1" 형식을 유지한다
PROMPT_VERSION = f"v{REPORT_PROMPT_VERSION}"


@dataclass(frozen=True)
class ReportPrompt:
    version: int
    text: str
    fingerprint: str  # 앞 12자리 sha256

    @property
    def label(self) -> str:
        return f"v{self.version}"


@lru_cache(maxsize=4)
def load_report_prompt(prompts_dir: Path, version: int = REPORT_PROMPT_VERSION) -> ReportPrompt:
    path = Path(prompts_dir) / f"report-v{version}.md"
    if not path.exists():
        raise FileNotFoundError(f"보고서 프롬프트 파일이 없습니다: {path}")
    text = path.read_text(encoding="utf-8").strip()
    digest = hashlib.sha256(text.encode("utf-8")).hexdigest()[:12]
    return ReportPrompt(version, text, digest)


def build_user_prompt(summary: str) -> str:
    return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
각 해석에 사용한 근거 점수를 함께 제시하세요.
"""
