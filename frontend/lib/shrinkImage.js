const MAX_SIDE = 2576; // 서버가 쓰는 긴 변 상한과 같다
const MAX_BYTES = 8 * 1024 * 1024; // 서버 업로드 한도(10MB)보다 여유 있게

// 아이폰 사진(수십 MB)을 서버 한도에 맞게 줄인다. 이미 작으면 원본을 그대로 쓴다.
// EXIF 회전은 createImageBitmap이 적용해 주므로 세워 찍은 사진도 바로 선다.
export async function shrinkImage(file) {
  let bitmap;
  try {
    bitmap = await createImageBitmap(file);
  } catch {
    return file; // 읽지 못하면 서버가 판단하게 원본을 보낸다
  }
  const scale = Math.min(1, MAX_SIDE / Math.max(bitmap.width, bitmap.height));
  if (scale === 1 && file.size <= MAX_BYTES) {
    bitmap.close();
    return file;
  }
  const canvas = document.createElement("canvas");
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  canvas.getContext("2d").drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();
  const toBlob = (quality) => new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
  let blob = await toBlob(0.9);
  if (blob && blob.size > MAX_BYTES) blob = await toBlob(0.7);
  if (!blob) return file;
  return new File([blob], file.name.replace(/\.\w+$/, "") + ".jpg", { type: "image/jpeg" });
}
