import Link from "next/link";
import AuthCard from "@/components/AuthCard";

export const metadata = { title: "페이지를 찾을 수 없습니다 · InkSight" };

// 없는 주소로 들어왔을 때 보이는 404 화면
export default function NotFound() {
  return (
    <AuthCard
      title="404 · 페이지를 찾을 수 없습니다"
      subtitle="주소가 잘못되었거나, 페이지가 옮겨졌거나 삭제되었을 수 있습니다."
      footer={<Link href="/notices">공지사항 보기</Link>}
    >
      <Link href="/" className="btn pri" style={{ display: "block", textAlign: "center" }}>
        처음 화면으로
      </Link>
    </AuthCard>
  );
}
