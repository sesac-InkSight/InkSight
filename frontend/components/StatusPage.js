import Link from "next/link";
import AuthCard from "./AuthCard";
import StatusActions from "./StatusActions";
import { STATUS_PAGES } from "@/lib/statusPages";

// HTTP 응답 코드 안내 화면의 공통 틀
export default function StatusPage({ code }) {
  const { title, message, action } = STATUS_PAGES[code];
  return (
    <AuthCard title={`${code} · ${title}`} subtitle={message} footer={<Link href="/notices">공지사항 보기</Link>}>
      <StatusActions action={action} />
    </AuthCard>
  );
}
