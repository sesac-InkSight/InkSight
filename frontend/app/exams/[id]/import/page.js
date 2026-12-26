"use client";

import OcrPage from "../ocr/page";

// 불러오기 화면은 사진 읽기 화면과 흐름이 같다(올리기 → 분석 → 검토 → 기록에 추가). 받는 파일과 문구만 다르다.
export default function ImportPage() {
  return <OcrPage importMode />;
}
