import styles from "./NoticeText.module.css";

// 그림은 사이트에 함께 넣어 둔 것(public/guide)만 보여 준다. 다른 주소를 적으면 글자 그대로 나온다
const IMAGE = /^!\[([^\]]*)\]\((\/guide\/[\w-]+\.png)\)$/;

const withBold = (text) => text.split(/\*\*(.+?)\*\*/g).map((part, i) => (i % 2 ? <b key={i}>{part}</b> : part));

// 공지 내용. **굵은 글씨**와, 한 줄에 따로 적은 ![설명](/guide/파일.png) 그림을 보여 주고 나머지는 적은 그대로 보여 준다
export default function NoticeText({ text }) {
  const blocks = [];
  for (const line of text.split(/\r?\n/)) {
    const image = IMAGE.exec(line.trim());
    if (image) blocks.push({ alt: image[1], src: image[2] });
    else if (blocks.at(-1)?.lines) blocks.at(-1).lines.push(line);
    else blocks.push({ lines: [line] });
  }
  return blocks.map((b, i) => {
    if (b.src) {
      return (
        <a key={i} className={styles.image} href={b.src} target="_blank" rel="noopener noreferrer" title="누르면 새 탭에서 크게 봅니다">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src={b.src} alt={b.alt} loading="lazy" />
        </a>
      );
    }
    const words = b.lines.join("\n").replace(/^\n+|\n+$/g, ""); // 그림 앞뒤의 빈 줄은 그림 여백이 대신한다
    return words && <p key={i}>{withBold(words)}</p>;
  });
}
