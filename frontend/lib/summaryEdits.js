// 구조적 요약 표에서 사용자가 고친 값(문자열)을 서버로 보낼 형식으로 바꾼다.

// 원래 숫자였던 칸에 숫자를 넣었으면 숫자로 바꾼다. 아니면 그대로 보낸다(타입이 틀리면 서버가 400으로 거절한다)
export const toType = (raw, original) => {
  const n = Number(raw);
  return typeof original === "number" && raw.trim() !== "" && !Number.isNaN(n) ? n : raw;
};

// edits: { 구역: { 항목: "입력한 글" } }, summary: 서버가 준 요약(원래 값)
// "1:0" → { left: 1, right: 0 }. 한쪽을 비우면 그쪽은 지금 값을 유지하고, 세 번째 이후 조각은 버린다.
export function buildPayload(edits, summary) {
  const out = {};
  for (const [category, values] of Object.entries(edits)) {
    out[category] = {};
    for (const [k, v] of Object.entries(values)) {
      const o = summary[category]?.[k];
      if (o instanceof Object && "left" in o) {
        const [l = "", r = ""] = v.split(":").map((x) => x.trim());
        out[category][k] = {
          left: l === "" ? o["left"] : toType(l, o["left"]),
          right: r === "" ? o["right"] : toType(r, o["right"]),
        };
      } else {
        out[category][k] = toType(v, o);
      }
    }
  }
  return out;
}
