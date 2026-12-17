"""버전 붙은 프롬프트 파일 읽기.

- 파일: prompts/coding-v{N}.md. 서비스와 정답 세트 평가가 같은 파일을 쓴다.
- `{{include: 경로}}`는 private-data 폴더 기준 파일을 그 자리에 넣는다.
  채점 규칙 요약은 저작권 자료를 바탕으로 해서 private-data에만 두기 때문이다.
- 넣은 뒤 전체 글의 해시(fingerprint)를 함께 돌려준다. 규칙 파일이 바뀌면 해시가 바뀌므로
  "같은 버전 번호인데 내용이 다른" 일을 평가 기록에서 잡을 수 있다.
"""
import hashlib
import re
from dataclasses import dataclass
from pathlib import Path

_INCLUDE = re.compile(r"\{\{\s*include:\s*([^}]+?)\s*\}\}")


_OPTIONS = re.compile(r"\A\s*<!--\s*options:\s*([^>]*?)\s*-->\s*")
KNOWN_OPTIONS = {"evidence_first", "rule_recheck", "format_feedback", "fq_table", "review_hints",
                 "cues", "popular_list", "location_notes", "fq_rotation"}


@dataclass(frozen=True)
class Prompt:
    version: int
    text: str
    fingerprint: str  # 앞 12자리 sha256
    # 파일 맨 위 `<!-- options: evidence_first, rule_recheck -->` 줄로 켜는 동작. 버전마다 동작을 파일에 고정해
    # 옛 버전도 그대로 다시 평가할 수 있게 한다.
    #  - evidence_first: 출력 칸 중 근거(evidence)를 맨 앞에 둔다
    #  - rule_recheck: 기호 조합 규칙(app/rules.py)에 어긋나면 위반 내용을 알려 주고 한 번 다시 묻는다
    #  - format_feedback: 출력 형식 오류로 다시 요청할 때 무엇이 틀렸는지 알려 준다(같은 실수 반복 방지)
    #  - fq_table: 형태질 표 항목 이름을 보여 주고 모델은 맞는 항목(fq_item)만 고른다. 형태질 값은 프로그램이 표에서 꺼낸다
    #  - review_hints: 확인이 필요한 칸(uncertain)과 칸별 대안(alternatives)을 함께 낸다. 임상심리사가 그 칸만 보게 하려고
    #  - cues(v5): 수검자 말에서 찾은 결정인 단서 낱말을 후보로 보여 준다(app/cues.py). 판단은 모델이 한다
    #  - popular_list(v5): 그 영역의 평범반응 목록을 번호로 보여 주고 모델은 번호(p_item)만 고른다. P는 프로그램이 정한다
    #  - location_notes(v5): 프로그램이 반응영역을 판정하며 남긴 메모(경계에 걸침, Dd 후보 등)를 보여 준다
    #  - fq_rotation(v5): 형태질 표 항목의 방향 조건을 따른다. 카드를 돌리지 않았으면 돌린 위치 전용 항목은 빼고,
    #    돌렸으면 그 방향 항목을 먼저 쓴다
    options: frozenset = frozenset()

    @property
    def evidence_first(self) -> bool:
        return "evidence_first" in self.options

    @property
    def rule_recheck(self) -> bool:
        return "rule_recheck" in self.options

    @property
    def format_feedback(self) -> bool:
        return "format_feedback" in self.options

    @property
    def fq_table(self) -> bool:
        return "fq_table" in self.options

    @property
    def review_hints(self) -> bool:
        return "review_hints" in self.options

    @property
    def cues(self) -> bool:
        return "cues" in self.options

    @property
    def popular_list(self) -> bool:
        return "popular_list" in self.options

    @property
    def location_notes(self) -> bool:
        return "location_notes" in self.options

    @property
    def fq_rotation(self) -> bool:
        return "fq_rotation" in self.options


def latest_version(prompts_dir: Path) -> int:
    nums = [int(m.group(1)) for p in prompts_dir.glob("coding-v*.md")
            if (m := re.fullmatch(r"coding-v(\d+)\.md", p.name))]
    if not nums:
        raise FileNotFoundError(f"프롬프트 파일이 없습니다: {prompts_dir}")
    return max(nums)


# (경로, 버전) → (읽은 파일들의 수정 시각, 프롬프트). 프롬프트 파일이나 넣은 규칙 파일이 바뀌면 다시 읽는다
_cache: dict[tuple, tuple[dict, Prompt]] = {}


def _stamps(files) -> dict:
    return {f: f.stat().st_mtime_ns if f.exists() else None for f in files}


def load_prompt(prompts_dir: Path, private_dir: Path, version: int) -> Prompt:
    key = (prompts_dir, private_dir, version)
    hit = _cache.get(key)
    if hit and _stamps(hit[0]) == hit[0]:
        return hit[1]
    files = [prompts_dir / f"coding-v{version}.md"]
    prompt = _load(prompts_dir, private_dir, version, files)
    _cache[key] = (_stamps(files), prompt)
    return prompt


def _load(prompts_dir: Path, private_dir: Path, version: int, files: list) -> Prompt:
    path = prompts_dir / f"coding-v{version}.md"
    if not path.exists():
        raise FileNotFoundError(f"프롬프트 파일이 없습니다: {path}")
    raw = path.read_text(encoding="utf-8")
    options = frozenset()
    if m := _OPTIONS.match(raw):
        options = frozenset(o.strip() for o in m.group(1).split(",") if o.strip())
        unknown = options - KNOWN_OPTIONS
        if unknown:
            raise ValueError(f"{path.name}: 알 수 없는 옵션 {sorted(unknown)}")
        raw = raw[m.end():]

    def include(m: re.Match) -> str:
        target = (private_dir / m.group(1)).resolve()
        if not target.is_relative_to(private_dir):
            raise ValueError(f"private-data 밖의 파일은 넣을 수 없습니다: {m.group(1)}")
        if not target.exists():
            raise FileNotFoundError(f"프롬프트가 넣을 파일이 없습니다: {target} (PRIVATE_DATA_PATH 확인)")
        files.append(target)
        body = target.read_text(encoding="utf-8")
        # 규칙 파일 맨 위 제목·출처 안내(> 인용)는 모델에 필요 없으므로 뺀다
        lines = [ln for ln in body.splitlines() if not ln.startswith(("# ", ">"))]
        return "\n".join(lines).strip()

    text = _INCLUDE.sub(include, raw).strip()
    # 옵션도 동작을 바꾸므로 지문에 넣는다
    hashed = (",".join(sorted(options)) + "\n" + text) if options else text
    digest = hashlib.sha256(hashed.encode("utf-8")).hexdigest()[:12]
    return Prompt(version, text, digest, options)
