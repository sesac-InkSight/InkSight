export const FEATURE = { CODING: "부호화", REPORT: "보고서", JUDGE: "보고서 평가", OCR: "사진 읽기" };

export const count = (n) => Number(n).toLocaleString("ko-KR");
// 요청 하나는 1센트도 안 될 때가 많아 네 자리까지 보여 준다
export const smallUsd = (n) => (n == null ? "-" : `$${Number(n).toFixed(4)}`);

/** 합계 한 줄의 요청 1건 평균. 금액은 단가를 모르는 요청을 빼고 나눈다(모두 모르면 null) */
export function average({ requests, unpriced, inputTokens, outputTokens, costUsd }) {
  const priced = requests - unpriced;
  return { tokens: (inputTokens + outputTokens) / requests, cost: priced > 0 ? costUsd / priced : null };
}
