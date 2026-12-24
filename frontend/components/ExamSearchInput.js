"use client";

import SuggestInput from "@/components/SuggestInput";
import { api } from "@/lib/api";

// 내담자 코드·이름 검색창. 글자를 치면 저장된 내담자 코드와 이름에서 추천이 뜨고,
// 고르면 onPick(추천어)을 부른다(고른 것으로 바로 검색한다). 추천에 없는 글자도 그대로 검색할 수 있다.
// value/onChange는 문자열이고 나머지 props는 input에 넘긴다.
export default function ExamSearchInput({ onPick, ...props }) {
  return (
    <SuggestInput
      {...props}
      wrapStyle={{ flex: 1 }}
      search={api.suggestExams}
      toText={(s) => s.text}
      toNote={(s) => (s.kind === "code" ? "내담자 코드" : "이름")}
      getKey={(s) => s.kind + s.text}
      onSelect={(s) => onPick?.(s.text)}
    />
  );
}
