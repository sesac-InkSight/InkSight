import { OcrConsentGate } from "@/components/OcrConsentModal";

export const metadata = { title: "문서 불러오기" };

export default function Layout({ children }) {
  return <OcrConsentGate importMode>{children}</OcrConsentGate>;
}
