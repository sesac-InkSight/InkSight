import { notFound } from "next/navigation";
import StatusPage from "@/components/StatusPage";
import { STATUS_PAGES } from "@/lib/statusPages";

// /error/403 처럼 응답 코드별 안내 화면. 목록에 없는 코드는 404 화면으로 간다.
// 미리 만들어 두지 않는다(generateStaticParams를 쓰면 스크립트에 CSP 번호가 붙지 않아 막힌다).
export async function generateMetadata({ params }) {
  const { code } = await params;
  // 오류 화면은 검색엔진 색인에서 뺀다
  return { title: `${code} ${STATUS_PAGES[code]?.title ?? ""}`, robots: { index: false, follow: false } };
}

export default async function ErrorByCode({ params }) {
  const { code } = await params;
  if (!Object.hasOwn(STATUS_PAGES, code)) notFound();
  return <StatusPage code={Number(code)} />;
}
