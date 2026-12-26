import { OcrConsentGate } from "@/components/OcrConsentModal";

// 클라이언트 화면은 제목을 직접 정할 수 없어서 폴더마다 이 파일로 정한다. 뒤의 " · InkSight"는 app/layout.js의 template이 붙인다
export const metadata = { title: "검사지 사진으로 입력" };

export default function Layout({ children }) {
  return <OcrConsentGate>{children}</OcrConsentGate>;
}
