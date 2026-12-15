import StatusPage from "@/components/StatusPage";
import { STATUS_CODES, STATUS_PAGES } from "@/lib/statusPages";

// /error/403 처럼 응답 코드별 안내 화면. 목록에 없는 코드는 404 화면으로 간다.
export const dynamicParams = false;

export const generateStaticParams = () => STATUS_CODES.map((c) => ({ code: String(c) }));

export async function generateMetadata({ params }) {
  const { code } = await params;
  return { title: `${code} ${STATUS_PAGES[code]?.title ?? ""} · InkSight` };
}

export default async function ErrorByCode({ params }) {
  const { code } = await params;
  return <StatusPage code={Number(code)} />;
}
