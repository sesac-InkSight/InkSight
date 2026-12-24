const MAX_SIDE = 2576; // 서버가 쓰는 긴 변 상한과 같다
const MAX_BYTES = 8 * 1024 * 1024; // 서버 업로드 한도(10MB)보다 여유 있게

// 이미지 크기만 먼저 읽는다(EXIF 회전이 적용된 크기). 전체를 디코드하지 않아 빠르다.
const readSize = (file) =>
  new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      resolve({ width: img.naturalWidth, height: img.naturalHeight });
      URL.revokeObjectURL(url);
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error("이미지를 읽지 못했습니다."));
    };
    img.src = url;
  });

// 아이폰 사진(수십 MB)을 서버 한도에 맞게 줄인다. 이미 작은 JPEG는 원본을 그대로 쓴다.
// 줄이지 못했는데 원본이 한도를 넘으면 서버로 보내 봐야 실패하므로 여기서 이유를 알려 준다.
export async function shrinkImage(file) {
  try {
    const { width, height } = await readSize(file);
    const scale = Math.min(1, MAX_SIDE / Math.max(width, height));
    if (scale === 1 && file.size <= MAX_BYTES && file.type === "image/jpeg") return file; // PNG 등은 작아도 투명 부분이 있을 수 있어 흰 배경 JPEG로 바꾼다
    const w = Math.round(width * scale);
    const h = Math.round(height * scale);
    // 줄여서 디코드하면 수천만 화소 사진도 메모리를 적게 쓴다. 옵션을 모르는 브라우저는 크기만 무시하므로 아래에서 다시 줄인다.
    const bitmap = await createImageBitmap(file, { resizeWidth: w, resizeHeight: h, resizeQuality: "high" });
    const canvas = document.createElement("canvas");
    canvas.width = w;
    canvas.height = h;
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "#fff"; // JPEG는 투명을 담지 못해 검게 나오므로 흰 종이 위에 그린다
    ctx.fillRect(0, 0, w, h);
    ctx.drawImage(bitmap, 0, 0, w, h);
    bitmap.close();
    const toBlob = (quality) => new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
    let blob = await toBlob(0.9);
    if (blob && blob.size > MAX_BYTES) blob = await toBlob(0.7);
    if (!blob) throw new Error("이미지를 변환하지 못했습니다.");
    return new File([blob], file.name.replace(/\.\w+$/, "") + ".jpg", { type: "image/jpeg" });
  } catch (e) {
    console.warn("사진 줄이기 실패:", e);
    if (file.size > MAX_BYTES) {
      throw new Error("사진을 줄이지 못했습니다. 10MB 이하로 줄이거나 JPEG·PNG로 저장해 다시 올려 주세요.");
    }
    return file;
  }
}
