import { useRef } from "react";

// 목록을 다시 받을 때 먼저 보낸 요청이 늦게 도착해 최신 결과를 덮어쓰지 않게 한다.
// 요청을 보내기 전에 const fresh = next()를 부르고, 응답을 받은 뒤 fresh()가 false면(그사이 새 요청을 보냈으면) 버린다.
export function useLatest() {
  const n = useRef(0);
  return () => {
    const mine = ++n.current;
    return () => mine === n.current;
  };
}
