import Link from "next/link";
import AuthCard from "./AuthCard";
import StatusActions from "./StatusActions";
import { statusPageOf } from "@/lib/statusPages";

// HTTP 응답 코드 안내 화면의 공통 틀. 목록에 없는 코드는 기본 오류 안내(statusPageOf)로 보여 준다.
// message를 주면 기본 문구 대신 보여 준다. 사용자에게 그대로 노출되므로 안전한 문장만 넘길 것
// (서버가 사용자용으로 만든 ApiException 메시지 등). 예외 객체의 message나 스택은 넘기지 않는다.
// URL 쿼리에서는 읽지 않는다. 주소로 임의의 문구를 끼워 넣는 일을 막기 위해서다.
// onRetry가 있으면 "다시 시도"가 그 함수를 부른다(오류 경계의 reset). 없으면 이전 화면으로 돌아간다.
export default function StatusPage({ code, message, onRetry }) {
  const { title, message: defaultMessage, action } = statusPageOf(code);
  return (
    <AuthCard title={Number.isInteger(Number(code)) && Number(code) >= 400 && Number(code) < 600 ? `${code} · ${title}` : title} subtitle={message || defaultMessage} footer={<Link href="/notices">공지사항 보기</Link>}>
      <StatusActions action={action} onRetry={onRetry} />
    </AuthCard>
  );
}
