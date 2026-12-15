import Link from "next/link";
import AuthCard from "./AuthCard";
import StatusActions from "./StatusActions";
import { STATUS_PAGES } from "@/lib/statusPages";

// HTTP 응답 코드 안내 화면의 공통 틀
// onRetry가 있으면 "다시 시도"가 그 함수를 부른다(오류 경계의 reset). 없으면 이전 화면으로 돌아간다.
export default function StatusPage({ code, onRetry }) {
  const { title, message, action } = STATUS_PAGES[code];
  return (
    <AuthCard title={`${code} · ${title}`} subtitle={message} footer={<Link href="/notices">공지사항 보기</Link>}>
      <StatusActions action={action} onRetry={onRetry} />
    </AuthCard>
  );
}
