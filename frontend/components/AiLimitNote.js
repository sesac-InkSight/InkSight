"use client";

import { useEffect, useState } from "react";
import { api } from "@/lib/api";

// 검사 하나에서 AI가 분석하는 반응 수. 서버의 CodingService.MAX_AI_RESPONSES와 같다
export const MAX_AI_RESPONSES = 30;

// 파일럿 동안의 하루 AI 횟수와 오늘 남은 횟수. feature는 "coding" 또는 "report", 분석이나 보고서가 끝나 검사가 바뀌면 다시 확인한다
export default function AiLimitNote({ feature, doc }) {
  const [limit, setLimit] = useState(null);
  useEffect(() => {
    api.aiLimit().then(setLimit).catch(() => {}); // 못 읽어도 화면은 쓸 수 있다. 한도는 서버가 막는다
  }, [doc.state, doc.recordVersion]);
  if (!limit?.limit) return null;
  const coding = feature === "coding";
  const left = coding ? limit.codingLeft : limit.reportLeft;
  return (
    <span>
      파일럿 운영 중이라 {coding ? "AI 부호화 분석은" : "AI 보고서 초안은"} 하루 {limit.limit}번까지 할 수 있습니다.{" "}
      <b>{left > 0 ? `오늘 ${left}번 남았습니다.` : `오늘은 모두 썼습니다. 내일 다시 하거나 AI 없이 직접 ${coding ? "입력" : "작성"}할 수 있습니다.`}</b>
      {coding && ` 검사 하나에 앞의 반응 ${MAX_AI_RESPONSES}개까지 AI가 분석합니다.`}
    </span>
  );
}
