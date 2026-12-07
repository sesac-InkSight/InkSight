import { redirect } from "next/navigation";

// /admin 으로 오면 문의 관리로 보낸다(로그인 확인은 그 화면에서 한다)
export default function AdminHome() {
  redirect("/admin/inquiries");
}
