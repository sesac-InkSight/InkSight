"use client";

import SuggestInput from "@/components/SuggestInput";
import { api } from "@/lib/api";

// 병원 이름 입력칸. 글자를 치면 병원 목록에서 추천이 뜬다(외부 병원 API로 바꿔도 이 화면은 그대로).
// 추천에 없는 이름도 그대로 쓸 수 있다. value/onChange는 문자열이고 나머지 props는 input에 넘긴다.
export default function HospitalInput(props) {
  return (
    <SuggestInput
      {...props}
      search={(q) => api.searchHospitals(q, 30)}
      toText={(h) => h.name}
      toNote={(h) => h.region}
      getKey={(h) => h.name + h.region}
    />
  );
}
