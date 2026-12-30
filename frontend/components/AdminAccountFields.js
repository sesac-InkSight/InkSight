import { PASSWORD_HINT, PASSWORD_RULE } from "@/lib/api";
import styles from "./Board.module.css";

// 아이디·비밀번호 입력 칸(첫 관리자 만들기, 관리자 추가가 함께 쓴다). 규칙은 백엔드 SignupRequest와 같다.
export function accountError({ loginId, password, confirm }) {
  if (!/^[A-Za-z0-9._-]{4,45}$/.test(loginId)) return "아이디는 영문·숫자·. _ - 로 4~45자입니다.";
  if (!PASSWORD_RULE.test(password)) return `비밀번호는 ${PASSWORD_HINT}로 입력해 주세요.`;
  if (password !== confirm) return "비밀번호 확인이 맞지 않습니다.";
  return "";
}

export default function AdminAccountFields({ form, setForm }) {
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value });
  return (
    <>
      <label className={styles.field}>
        <span>아이디 (영문·숫자·. _ - 4~45자)</span>
        <input className="input" required autoComplete="username" value={form.loginId} onChange={set("loginId")} />
      </label>
      <label className={styles.field}>
        <span>비밀번호 ({PASSWORD_HINT})</span>
        <input
          className="input"
          type="password"
          required
          autoComplete="new-password"
          value={form.password}
          onChange={set("password")}
        />
      </label>
      <label className={styles.field}>
        <span>비밀번호 확인</span>
        <input
          className="input"
          type="password"
          required
          autoComplete="new-password"
          value={form.confirm}
          onChange={set("confirm")}
        />
      </label>
    </>
  );
}
