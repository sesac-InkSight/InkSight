"""사진 읽기(OCR)를 OpenAI로 쓰기 전에, 가짜 데이터 사진 한 장으로 실제 호출이 되는지 확인한다.

OpenAIClient.read_image는 키 없이 짠 코드라 실제 호출로 시험한 적이 없다. 이 스크립트가 그 시험이다.
돈이 드는 호출을 딱 한 번(1차 읽기만, 다시 읽기 없음) 보낸다.

사용: ai-server 폴더에서
    AI_API_KEY_OPENAI=... .venv/bin/python eval/check_openai_ocr.py 사진.jpg
키는 환경 변수나 ai-server/.env로만 준다(파일·채팅에 적지 않는다). 사진은 가짜 데이터만 쓴다(실제 내담자 사진 금지).
--provider fake로 부르면 호출 없이 스크립트만 시험한다.
"""
import argparse
import asyncio
import io
import os
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from PIL import Image  # noqa: E402

from app import ocr  # noqa: E402
from app.config import load_settings  # noqa: E402
from app.llm import FatalLLMError, LLMClient, RetryableLLMError, make_client  # noqa: E402

MAX_SIDE = 2576  # Spring이 서버로 보내는 크기 상한과 같다


def load_jpeg(path: Path) -> bytes:
    """사진을 Spring이 보내는 것과 같은 모양(긴 변 2576px 이하 JPEG)으로 만든다."""
    with Image.open(path) as img:
        img = img.convert("RGB")
        img.thumbnail((MAX_SIDE, MAX_SIDE))
        out = io.BytesIO()
        img.save(out, "JPEG", quality=90)
    return out.getvalue()


def summarize(text: str) -> tuple[list[str], dict | None]:
    """모델이 돌려준 글이 서비스가 기대하는 모양인지 살펴 (문제 목록, 초안)을 돌려준다."""
    problems = []
    draft = ocr._json_of(text)
    if draft is None:
        return ["JSON 객체를 꺼내지 못했습니다(글 앞뒤 설명이나 형식 오류)"], None
    cards = draft.get("cards")
    if not isinstance(cards, list):
        problems.append("cards 목록이 없습니다")
        return problems, draft
    for c in cards:
        if not isinstance(c, dict) or not isinstance(c.get("responses"), list):
            problems.append("cards 항목에 responses 목록이 없습니다")
            continue
        for r in c["responses"]:
            if not isinstance(r, dict) or not isinstance(r.get("responseText"), str):
                problems.append("반응에 responseText 글이 없습니다")
            elif not isinstance(r.get("rowBox"), dict):
                problems.append("반응에 rowBox가 없습니다(다시 읽기에 쓰는 값)")
    return sorted(set(problems)), draft


def _list(value) -> list:
    return value if isinstance(value, list) else []


async def check(jpeg: bytes, client: LLMClient) -> int:
    t0 = time.monotonic()
    try:
        result = await client.read_image(jpeg, ocr.PROMPT)
    except RetryableLLMError as e:
        print(f"실패(일시 오류일 수 있음, 다시 시도): {e}")
        return 1
    except FatalLLMError as e:
        print(f"실패(요청이 거절됨. 키·모델 이름·권한 확인): {e}")
        return 1
    print(f"호출 성공: 모델 {client.ocr_model}, {time.monotonic() - t0:.1f}초, 토큰 {result.usage}")
    problems, draft = summarize(result.text)
    if draft is not None:
        # 모양이 틀린 답도 여기까지 온다. 목록과 객체만 골라 보여 주고, 틀린 점은 아래에서 알린다
        cards = [c for c in _list(draft.get("cards")) if isinstance(c, dict)]
        rows = sum(len(_list(c.get("responses"))) for c in cards)
        print(f"읽은 카드 {len(cards)}장, 반응 {rows}행 (카드 번호: {[c.get('cardNo') for c in cards]})")
        for c in cards[:2]:
            for r in [r for r in _list(c.get("responses")) if isinstance(r, dict)][:2]:
                print(f"  - {str(r.get('responseText'))[:40]!r} / {str(r.get('inquiryText'))[:40]!r}")
    if problems:
        print("서비스가 기대하는 모양과 다릅니다:")
        for p in problems:
            print(f"  ! {p}")
        return 2
    print("OK: 서비스가 기대하는 JSON 모양입니다. 사진 속 글과 읽은 글을 눈으로 비교해 정확도도 확인하세요.")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("image", type=Path, help="가짜 데이터로 만든 검사지 사진(JPEG·PNG)")
    ap.add_argument("--provider", default="openai", help="시험할 회사(기본 openai). fake면 호출 없이 스크립트만 시험")
    ap.add_argument("--model", default=None, help="사진 읽기 모델(기본: AI_OCR_MODEL_OPENAI 또는 설정 기본값)")
    args = ap.parse_args()
    # .env에 AI_OCR_PROVIDER=anthropic이 있어도, 이 시험은 고른 회사의 모델로만 부른다(다른 회사 모델 이름을 보내지 않게)
    os.environ["AI_OCR_PROVIDER"] = args.provider
    over = {"provider": args.provider}
    if args.model:
        over["ocr_model"] = args.model
    try:
        s = load_settings(**over)
        client = make_client(s)
        jpeg = load_jpeg(args.image)
    except (FatalLLMError, ValueError, OSError) as e:
        print(f"시작하지 못했습니다: {e}")
        return 1
    print(f"{args.image.name}: {len(jpeg) // 1024}KB JPEG로 변환, 회사 {args.provider}, 모델 {client.ocr_model}")
    return asyncio.run(check(jpeg, client))


if __name__ == "__main__":
    sys.exit(main())
