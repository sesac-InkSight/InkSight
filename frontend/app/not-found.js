import StatusPage from "@/components/StatusPage";

// 오류 화면은 검색엔진 색인에서 뺀다
export const metadata = { title: "페이지를 찾을 수 없습니다 · InkSight", robots: { index: false, follow: false } };

// 없는 주소로 들어왔을 때 보이는 404 화면
export default function NotFound() {
  return <StatusPage code={404} />;
}
