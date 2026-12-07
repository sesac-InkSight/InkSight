import styles from "./Board.module.css";

// 쪽 넘기기. 한 쪽뿐이면 그리지 않는다.
export default function Pager({ data, page, setPage }) {
  if (!data || data.totalPages <= 1) return null;
  return (
    <div className={styles.pager}>
      <button className="btn sm" disabled={page === 0} onClick={() => setPage(page - 1)}>
        ‹ 이전
      </button>
      <span className="ex">
        {page + 1} / {data.totalPages}
      </span>
      <button className="btn sm" disabled={page + 1 >= data.totalPages} onClick={() => setPage(page + 1)}>
        다음 ›
      </button>
    </div>
  );
}
