const PII_PATTERNS = [
  /\d{6}-[1-4]\d{6}/g,
  /\b01[016789]-?\d{3,4}-?\d{4}\b/g,
  /\b(?!01[016789]-?\d{3,4}-?\d{4}\b)(?!\d{3}-\d{2}-\d{5}\b)(?!\d{4}-\d{2}-\d{2}\b)\d{2,6}-\d{2,6}-\d{2,8}\b/g,
];

type TextItem = {
  str?: string;
  transform?: number[];
  width?: number;
  height?: number;
};

type OcrWord = {
  text?: string;
  bbox?: {
    x0?: number;
    y0?: number;
    x1?: number;
    y1?: number;
  };
};

export type SanitizedUpload = {
  files: File[];
  redactionCount: number;
};

export function countSensitiveText(text: string) {
  return PII_PATTERNS.reduce((total, pattern) => {
    pattern.lastIndex = 0;
    return total + Array.from(text.matchAll(pattern)).length;
  }, 0);
}

export function maskSensitiveText(text: string) {
  return text
    .replace(/(\d{6})-[1-4]\d{6}/g, "$1-*******")
    .replace(/\b(01[016789])-?(\d{3,4})-?(\d{4})\b/g, "$1-****-$3")
    .replace(/\b(?!01[016789]-?\d{3,4}-?\d{4}\b)(?!\d{3}-\d{2}-\d{5}\b)(?!\d{4}-\d{2}-\d{2}\b)(\d{2,6})-(\d{2,6})-(\d{2,8})\b/g, "$1-****-****");
}

export async function sanitizeFilesForUpload(inputFiles: File[]): Promise<SanitizedUpload> {
  const sanitized: File[] = [];
  let redactionCount = 0;

  for (const file of inputFiles) {
    const lowerName = file.name.toLowerCase();

    if (isPdf(file, lowerName)) {
      const result = await sanitizePdf(file).catch(() => null);
      if (result) {
        sanitized.push(result.file);
        redactionCount += result.count;
        continue;
      }
    }

    if (isImage(file, lowerName)) {
      const result = await sanitizeImage(file).catch(() => null);
      if (result) {
        sanitized.push(result.file);
        redactionCount += result.count;
        continue;
      }
    }

    const bytes = await file.arrayBuffer();
    const decoded = new TextDecoder("utf-8", { fatal: false }).decode(bytes);
    const count = countSensitiveText(decoded);
    redactionCount += count;

    if (count > 0 && canRewriteAsText(file, lowerName, decoded)) {
      sanitized.push(new File([maskSensitiveText(decoded)], file.name, { type: file.type || "text/plain" }));
    } else {
      sanitized.push(file);
    }
  }

  return { files: sanitized, redactionCount };
}

function isPdf(file: File, lowerName: string) {
  return file.type === "application/pdf" || lowerName.endsWith(".pdf");
}

function isImage(file: File, lowerName: string) {
  return file.type.startsWith("image/") || /\.(png|jpe?g|webp|bmp)$/i.test(lowerName);
}

function canRewriteAsText(file: File, lowerName: string, decoded: string) {
  const textLike = file.type.startsWith("text/") || /\.(txt|csv|md|json|xml)$/i.test(lowerName);
  const syntheticPdf = lowerName.endsWith(".pdf") && decoded.startsWith("%PDF") && decoded.includes("stream") === false;
  return textLike || syntheticPdf;
}

function containsSensitiveText(text?: string) {
  if (!text) return false;
  return PII_PATTERNS.some((pattern) => {
    pattern.lastIndex = 0;
    return pattern.test(text);
  });
}

async function sanitizePdf(file: File): Promise<{ file: File; count: number }> {
  const [{ PDFDocument }, pdfjs] = await Promise.all([import("pdf-lib"), import("pdfjs-dist")]);
  pdfjs.GlobalWorkerOptions.workerSrc = new URL("pdfjs-dist/build/pdf.worker.mjs", import.meta.url).toString();

  const sourceBytes = await file.arrayBuffer();
  const pdf = await pdfjs.getDocument({ data: new Uint8Array(sourceBytes) }).promise;
  const outputPdf = await PDFDocument.create();
  let redactionCount = 0;

  for (let pageNumber = 1; pageNumber <= pdf.numPages; pageNumber += 1) {
    const page = await pdf.getPage(pageNumber);
    const viewport = page.getViewport({ scale: 2 });
    const canvas = document.createElement("canvas");
    const context = canvas.getContext("2d");
    if (!context) throw new Error("Canvas context is unavailable.");

    canvas.width = Math.ceil(viewport.width);
    canvas.height = Math.ceil(viewport.height);
    await page.render({ canvas, canvasContext: context, viewport }).promise;

    const textContent = await page.getTextContent();
    for (const item of textContent.items as TextItem[]) {
      if (!containsSensitiveText(item.str)) continue;
      const transform = item.transform ?? [];
      const x = transform[4] ?? 0;
      const y = transform[5] ?? 0;
      const width = item.width ?? Math.max(28, (item.str?.length ?? 1) * 7);
      const height = Math.max(item.height ?? Math.abs(transform[3] ?? 10), 10);
      const rect = (viewport as unknown as { convertToViewportRectangle(rect: number[]): number[] }).convertToViewportRectangle([x, y, x + width, y + height]);
      const left = Math.min(rect[0], rect[2]);
      const top = Math.min(rect[1], rect[3]);
      const rectWidth = Math.abs(rect[2] - rect[0]);
      const rectHeight = Math.max(Math.abs(rect[3] - rect[1]), 12);
      context.fillStyle = "#ffffff";
      context.fillRect(left - 2, top - 2, rectWidth + 4, rectHeight + 4);
      redactionCount += countSensitiveText(item.str ?? "");
    }

    const pngBytes = await canvasToBytes(canvas);
    const image = await outputPdf.embedPng(pngBytes);
    const newPage = outputPdf.addPage([canvas.width, canvas.height]);
    newPage.drawImage(image, { x: 0, y: 0, width: canvas.width, height: canvas.height });
  }

  if (redactionCount === 0) return { file, count: 0 };
  const redactedBytes = await outputPdf.save();
  return {
    file: new File([toArrayBuffer(redactedBytes)], file.name, { type: "application/pdf" }),
    count: redactionCount,
  };
}

async function sanitizeImage(file: File): Promise<{ file: File; count: number }> {
  const { recognize } = await import("tesseract.js");
  const result = await recognize(file, "kor+eng");
  const text = result.data.text ?? "";
  const redactionCount = countSensitiveText(text);
  if (redactionCount === 0) return { file, count: 0 };

  const image = await createImageBitmap(file);
  const canvas = document.createElement("canvas");
  const context = canvas.getContext("2d");
  if (!context) throw new Error("Canvas context is unavailable.");

  canvas.width = image.width;
  canvas.height = image.height;
  context.drawImage(image, 0, 0);
  context.fillStyle = "#ffffff";

  for (const word of ((result.data as unknown as { words?: OcrWord[] }).words ?? [])) {
    if (!containsSensitiveText(word.text)) continue;
    const box = word.bbox;
    if (!box) continue;
    const x0 = box.x0 ?? 0;
    const y0 = box.y0 ?? 0;
    const x1 = box.x1 ?? x0;
    const y1 = box.y1 ?? y0;
    context.fillRect(x0 - 4, y0 - 4, Math.max(8, x1 - x0 + 8), Math.max(8, y1 - y0 + 8));
  }

  const mimeType = file.type === "image/png" ? "image/png" : "image/jpeg";
  const bytes = await canvasToBytes(canvas, mimeType);
  return {
    file: new File([toArrayBuffer(bytes)], file.name, { type: mimeType }),
    count: redactionCount,
  };
}

function canvasToBytes(canvas: HTMLCanvasElement, type = "image/png") {
  return new Promise<Uint8Array>((resolve, reject) => {
    canvas.toBlob(
      async (blob) => {
        if (!blob) {
          reject(new Error("Canvas export failed."));
          return;
        }
        resolve(new Uint8Array(await blob.arrayBuffer()));
      },
      type,
      0.92,
    );
  });
}

function toArrayBuffer(bytes: Uint8Array) {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}
