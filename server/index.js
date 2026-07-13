import cors from "cors";
import { Document, HeadingLevel, Packer, Paragraph, Table, TableCell, TableRow, TextRun, WidthType } from "docx";
import ExcelJS from "exceljs";
import express from "express";
import { existsSync, createWriteStream, mkdirSync } from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { fileURLToPath } from "node:url";
import multer from "multer";
import PDFDocument from "pdfkit";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const PORT = Number(process.env.API_PORT ?? 8787);
const storageRoot = path.join(__dirname, "storage");
const uploadRoot = path.join(storageRoot, "uploads");
const reportRoot = path.join(storageRoot, "reports");
const dbPath = path.join(storageRoot, "db.json");
const requiredDisclaimer = "본 문서는 AI 자동 생성 초안이며 담당자의 최종 확인이 필수적으로 수반되어야 합니다.";
const supportedExtensions = new Set([".pdf", ".jpg", ".jpeg", ".png"]);
const imageExtensions = new Set([".jpg", ".jpeg", ".png"]);
const imageOcrEnabled = process.env.ENABLE_IMAGE_OCR !== "false";
const imageOcrTimeoutMs = Number(process.env.IMAGE_OCR_TIMEOUT_MS ?? 25000);

const defaultChecklist = [
  { id: "red-review", label: "빨강 항목 재확인 완료", checked: false },
  { id: "local-tax-request", label: "지방세 납세증명서 재발급 요청 완료", checked: false },
  { id: "business-number-cause", label: "사업자번호 불일치 원인 확인 완료", checked: false },
  { id: "expiration-recheck", label: "유효기간 현재일 기준 재검증 완료", checked: false },
  { id: "finance-comment", label: "재무 경고 항목 검토 의견 기재 완료", checked: false },
  { id: "evidence-links", label: "주요 필드 원문 근거 링크 최종 확인", checked: true },
];

const docTypeLabels = [
  "사업자등록증",
  "부가가치세 과세표준증명",
  "국세 납세증명서",
  "지방세 납세증명서",
  "임대차계약서",
  "재무제표 2개년",
  "미분류",
];

let db = { reviews: {} };

async function ensureStorage() {
  await fs.mkdir(uploadRoot, { recursive: true });
  await fs.mkdir(reportRoot, { recursive: true });
  if (!existsSync(dbPath)) {
    await fs.writeFile(dbPath, JSON.stringify(db, null, 2), "utf8");
  }
}

async function loadDb() {
  await ensureStorage();
  try {
    db = JSON.parse(await fs.readFile(dbPath, "utf8"));
    if (!db.reviews) db.reviews = {};
  } catch {
    db = { reviews: {} };
    await saveDb();
  }
}

async function saveDb() {
  await fs.writeFile(dbPath, JSON.stringify(db, null, 2), "utf8");
}

function safeName(name) {
  return name.normalize("NFC").replace(/[^\p{L}\p{N}._-]+/gu, "_").replace(/^_+|_+$/g, "") || "file";
}

function nowIso() {
  return new Date().toISOString();
}

function todayYmd() {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Seoul",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(new Date());
  const value = Object.fromEntries(parts.map((part) => [part.type, part.value]));
  return `${value.year}-${value.month}-${value.day}`;
}

function audit(event, actor, detail) {
  return {
    id: randomUUID(),
    time: new Date().toLocaleString("ko-KR", { timeZone: "Asia/Seoul", hour12: false }),
    event,
    actor,
    detail,
  };
}

function field(label, value, evidence, confidence, bbox, severity = "green") {
  return {
    id: randomUUID(),
    label,
    value: value || "미확인",
    evidence,
    confidence,
    bbox,
    severity,
  };
}

function normalizeDigits(value) {
  return String(value ?? "").replace(/[^\d.-]/g, "");
}

function normalizeAddress(value) {
  return String(value ?? "")
    .replace(/\s+/g, "")
    .replace(/서울특별시/g, "서울시")
    .toLowerCase();
}

function amountToNumber(value) {
  const raw = String(value ?? "").replace(/,/g, "");
  const number = Number(raw.match(/-?\d+(\.\d+)?/)?.[0] ?? 0);
  if (raw.includes("억")) return number * 100000000;
  if (raw.includes("백만")) return number * 1000000;
  return number;
}

function percentToNumber(value) {
  return Number(String(value ?? "").match(/-?\d+(\.\d+)?/)?.[0] ?? NaN);
}

function isMissing(value) {
  return !value || ["미확인", "OCR 텍스트 없음", "추출 필요"].includes(String(value));
}

function byType(documents, type) {
  return documents.find((document) => document.type === type || document.label === type);
}

function findField(document, label) {
  return document?.fields.find((candidate) => candidate.label === label);
}

function extractFirst(text, patterns) {
  for (const pattern of patterns) {
    const match = text.match(pattern);
    if (match?.[1]) return match[1].trim();
  }
  return "";
}

function extractBusinessNumber(text) {
  return text.match(/\d{3}-\d{2}-\d{5}/)?.[0] ?? "";
}

function extractDate(text, index = 0) {
  const matches = [...text.matchAll(/20\d{2}[.\-/년]\s?\d{1,2}[.\-/월]\s?\d{1,2}/g)].map((match) =>
    match[0].replace(/[년월]/g, "-").replace(/일/g, "").replace(/\./g, "-").replace(/--+/g, "-").replace(/-$/g, ""),
  );
  return matches[index] ?? "";
}

function extractMoney(text, index = 0) {
  const matches = [...text.matchAll(/-?[\d,]+(?:\.\d+)?\s?(?:원|억원|백만원)?/g)]
    .map((match) => match[0].trim())
    .filter((value) => value.replace(/[^\d]/g, "").length >= 4);
  return matches[index] ?? "";
}

async function withTimeout(promise, timeoutMs, timeoutMessage) {
  let timer;
  try {
    return await Promise.race([
      promise,
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error(timeoutMessage)), timeoutMs);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

function classifyDocument(file, text) {
  const extension = path.extname(file.originalname).toLowerCase();
  if (!supportedExtensions.has(extension)) {
    return { type: "미분류/미지원", label: "미분류", confidence: 35, status: "미분류/미지원", severity: "yellow" };
  }

  const corpus = `${file.originalname} ${text}`.toLowerCase();
  const candidates = [
    { type: "사업자등록증", label: "사업자등록증", keywords: ["사업자등록증", "등록번호", "business", "license", "registration"] },
    { type: "부가가치세 과세표준증명", label: "부가가치세 과세표준증명", keywords: ["부가가치세", "과세표준", "vat", "tax_base"] },
    { type: "국세 납세증명서", label: "국세 납세증명서", keywords: ["국세", "national_tax", "national tax"] },
    { type: "지방세 납세증명서", label: "지방세 납세증명서", keywords: ["지방세", "local_tax", "local tax"] },
    { type: "임대차계약서", label: "임대차계약서", keywords: ["임대차", "lease", "rent", "임대인", "임차인"] },
    { type: "재무제표 최근 2개년", label: "재무제표 2개년", keywords: ["재무제표", "손익계산서", "재무상태표", "financial", "statement", "balance", "income"] },
  ];

  const scored = candidates
    .map((candidate) => ({
      ...candidate,
      score: candidate.keywords.reduce((sum, keyword) => sum + (corpus.includes(keyword) ? 1 : 0), 0),
    }))
    .sort((a, b) => b.score - a.score)[0];

  if (!scored || scored.score === 0) {
    return { type: "미분류/미지원", label: "미분류", confidence: 48, status: "미분류/미지원", severity: "yellow" };
  }

  const confidence = Math.min(98, 76 + scored.score * 8 + (text.length > 100 ? 8 : 0));
  return { type: scored.type, label: scored.label, confidence, status: confidence >= 90 ? "완료" : "확인 필요", severity: confidence >= 90 ? "green" : "yellow" };
}

async function extractTextFromFile(file) {
  const extension = path.extname(file.originalname).toLowerCase();
  if (extension === ".pdf") {
    try {
      const pdfParse = (await import("pdf-parse")).default;
      const result = await pdfParse(await fs.readFile(file.path));
      return result.text?.trim() ?? "";
    } catch {
      return "";
    }
  }

  if (imageExtensions.has(extension) && imageOcrEnabled) {
    let worker;
    try {
      const { createWorker } = await import("tesseract.js");
      const ocrPromise = (async () => {
        worker = await createWorker("kor+eng");
        const result = await worker.recognize(file.path);
        return result.data.text?.trim() ?? "";
      })();
      return await withTimeout(ocrPromise, imageOcrTimeoutMs, "이미지 OCR 시간이 초과되었습니다.");
    } catch {
      return "";
    } finally {
      if (worker) await worker.terminate().catch(() => {});
    }
  }

  if ([".txt", ".csv", ".md", ".json"].includes(extension)) {
    return fs.readFile(file.path, "utf8");
  }

  return "";
}

function fieldsForClassification(classification, text, fileName) {
  const lowConfidence = text.length === 0;
  const confidence = lowConfidence ? 52 : Math.max(76, classification.confidence - 2);
  const evidence = lowConfidence ? "파일명/메타데이터 기반 추정" : "p.1 OCR 텍스트";
  const businessNumber = extractBusinessNumber(text);
  const representative = extractFirst(text, [/대표자(?:명)?\s*[:：]?\s*([가-힣A-Za-z]{2,20})/, /납세자(?:명)?\s*[:：]?\s*([가-힣A-Za-z]{2,20})/]);
  const companyName = extractFirst(text, [/(?:상호|법인명|회사명)\s*[:：]?\s*([^\n\r]+)/, /주식회사\s?[가-힣A-Za-z0-9]+/]);
  const address = extractFirst(text, [/(?:주소|소재지|사업장)\s*[:：]?\s*([^\n\r]+)/]);

  if (classification.type === "사업자등록증") {
    return [
      field("상호", companyName, evidence, confidence, "x32 y18 w42 h7", lowConfidence ? "yellow" : "green"),
      field("대표자명", representative, evidence, confidence, "x30 y36 w24 h6", lowConfidence ? "yellow" : "green"),
      field("사업자번호", businessNumber, evidence, confidence, "x28 y50 w34 h7", businessNumber ? "green" : "yellow"),
      field("사업장 주소", address, evidence, confidence, "x18 y64 w58 h8", address ? "green" : "yellow"),
    ];
  }

  if (classification.type === "부가가치세 과세표준증명") {
    return [
      field("사업자번호", businessNumber, evidence, confidence, "x25 y42 w35 h8", businessNumber ? "green" : "yellow"),
      field("과세기간", extractFirst(text, [/과세기간\s*[:：]?\s*([^\n\r]+)/]), evidence, confidence, "x24 y58 w38 h7", "green"),
      field("공급가액 합계", extractMoney(text), evidence, confidence, "x62 y72 w26 h10", "green"),
    ];
  }

  if (classification.type === "국세 납세증명서" || classification.type === "지방세 납세증명서") {
    return [
      field("납세자명", representative, evidence, confidence, "x28 y34 w18 h6", representative ? "green" : "yellow"),
      field("발급일", extractDate(text, 0), evidence, confidence, "x42 y68 w26 h6", "green"),
      field("유효기간", extractDate(text, 1) || extractDate(text, 0), evidence, confidence, "x48 y82 w26 h6", "green"),
    ];
  }

  if (classification.type === "임대차계약서") {
    return [
      field("소재지", address, evidence, confidence, "x16 y48 w62 h9", address ? "green" : "yellow"),
      field("계약기간", extractFirst(text, [/계약기간\s*[:：]?\s*([^\n\r]+)/]), evidence, confidence, "x20 y62 w50 h7", "green"),
      field("보증금", extractMoney(text), evidence, confidence, "x26 y74 w34 h7", "green"),
    ];
  }

  if (classification.type === "재무제표 최근 2개년") {
    const revenue2025 = extractMoney(text, 0);
    const revenue2024 = extractMoney(text, 1);
    const current = amountToNumber(revenue2025);
    const previous = amountToNumber(revenue2024);
    const delta = current && previous ? `${(((current - previous) / previous) * 100).toFixed(1)}%` : "미확인";
    return [
      field("2025 매출액", revenue2025, evidence, confidence, "x60 y42 w24 h8", revenue2025 ? "green" : "yellow"),
      field("2024 매출액", revenue2024, evidence, confidence, "x60 y52 w24 h8", revenue2024 ? "green" : "yellow"),
      field("매출 증감률", delta, "계산 필드", delta === "미확인" ? 50 : 100, "rule: revenue_delta", "yellow"),
      field("부채비율", extractFirst(text, [/부채비율\s*[:：]?\s*(-?\d+(?:\.\d+)?%?)/]), evidence, confidence, "x62 y64 w16 h8", "yellow"),
    ];
  }

  return [
    field("문서 유형", classification.label, "분류 엔진", classification.confidence, "n/a", "yellow"),
    field("처리 상태", `${fileName} 수동 확인 필요`, "업로드 정책", classification.confidence, "n/a", "yellow"),
  ];
}

async function analyzeUpload(file) {
  const text = await extractTextFromFile(file);
  const classification = classifyDocument(file, text);
  const extractedFields = fieldsForClassification(classification, text, file.originalname);

  return {
    id: randomUUID(),
    ...classification,
    fileName: file.originalname,
    storedName: path.basename(file.path),
    mimeType: file.mimetype,
    size: file.size,
    previewText: text.slice(0, 1400),
    fields: extractedFields,
  };
}

function sampleDocuments() {
  return [
    {
      id: randomUUID(),
      type: "사업자등록증",
      fileName: "business_license.pdf",
      label: "사업자등록증",
      confidence: 98,
      status: "완료",
      severity: "green",
      fields: [
        field("상호", "주식회사 미래테크", "p.1 상단", 99, "x32 y18 w42 h7", "green"),
        field("대표자명", "김철수", "p.1 본문", 98, "x30 y36 w24 h6", "green"),
        field("사업자번호", "123-45-67890", "p.1 등록번호", 99, "x28 y50 w34 h7", "green"),
        field("사업장 주소", "서울시 강남구 테헤란로 142", "p.1 소재지", 96, "x18 y64 w58 h8", "green"),
      ],
    },
    {
      id: randomUUID(),
      type: "부가가치세 과세표준증명",
      fileName: "vat_certificate.png",
      label: "부가가치세 과세표준증명",
      confidence: 96,
      status: "확인 필요",
      severity: "red",
      fields: [
        field("사업자번호", "123-45-67880", "p.1 사업자번호", 96, "x25 y42 w35 h8", "red"),
        field("과세기간", "2025.01-2025.12", "p.1 과세기간", 95, "x24 y58 w38 h7", "green"),
        field("공급가액 합계", "48,200,000,000원", "p.2 표", 94, "x62 y72 w26 h10", "green"),
      ],
    },
    {
      id: randomUUID(),
      type: "국세 납세증명서",
      fileName: "national_tax.pdf",
      label: "국세 납세증명서",
      confidence: 99,
      status: "완료",
      severity: "green",
      fields: [
        field("납세자명", "김철수", "p.1 납세자", 99, "x28 y32 w18 h6", "green"),
        field("발급일", "2026-06-20", "p.1 발급일", 99, "x42 y70 w26 h6", "green"),
        field("유효기간", "2026-09-20", "p.1 하단", 99, "x45 y82 w26 h6", "green"),
      ],
    },
    {
      id: randomUUID(),
      type: "지방세 납세증명서",
      fileName: "local_tax.jpg",
      label: "지방세 납세증명서",
      confidence: 97,
      status: "재요청",
      severity: "red",
      fields: [
        field("납세자명", "김철수", "p.1 납세자", 97, "x28 y34 w18 h6", "green"),
        field("발급일", "2026-02-01", "p.1 발급일", 97, "x42 y68 w26 h6", "green"),
        field("유효기간", "2026-05-01", "p.1 하단", 97, "x48 y82 w26 h6", "red"),
      ],
    },
    {
      id: randomUUID(),
      type: "임대차계약서",
      fileName: "lease_contract.pdf",
      label: "임대차계약서",
      confidence: 91,
      status: "확인 필요",
      severity: "yellow",
      fields: [
        field("소재지", "서울시 강남구 테헤란로 142", "p.2 목적물", 91, "x16 y48 w62 h9", "yellow"),
        field("계약기간", "2025-04-01 - 2027-03-31", "p.2 기간", 94, "x20 y62 w50 h7", "green"),
        field("보증금", "120,000,000원", "p.2 보증금", 93, "x26 y74 w34 h7", "green"),
      ],
    },
    {
      id: randomUUID(),
      type: "재무제표 최근 2개년",
      fileName: "financial_statement.pdf",
      label: "재무제표 2개년",
      confidence: 94,
      status: "확인 필요",
      severity: "yellow",
      fields: [
        field("2025 매출액", "48,200,000,000원", "p.3 손익계산서", 95, "x60 y42 w24 h8", "yellow"),
        field("2024 매출액", "61,500,000,000원", "p.3 손익계산서", 95, "x60 y52 w24 h8", "green"),
        field("매출 증감률", "-21.6%", "계산 필드", 100, "rule: revenue_delta", "yellow"),
        field("부채비율", "214%", "p.2 재무상태표", 94, "x62 y64 w16 h8", "yellow"),
      ],
    },
    {
      id: randomUUID(),
      type: "미분류/미지원",
      fileName: "income_scan.heic",
      label: "미분류",
      confidence: 42,
      status: "미분류/미지원",
      severity: "yellow",
      fields: [
        field("문서 유형", "지원하지 않는 형식", "업로드 정책", 42, "n/a", "yellow"),
        field("처리 상태", "재업로드 또는 수동 라벨링 필요", "분류 엔진", 42, "n/a", "yellow"),
      ],
    },
  ];
}

function makeRule(id, severity, title, detail, evidence, ownerAction) {
  return { id, severity, title, detail, evidence, ownerAction };
}

function evaluateRules(documents) {
  const business = byType(documents, "사업자등록증");
  const vat = byType(documents, "부가가치세 과세표준증명");
  const nationalTax = byType(documents, "국세 납세증명서");
  const localTax = byType(documents, "지방세 납세증명서");
  const lease = byType(documents, "임대차계약서");
  const finance = byType(documents, "재무제표 최근 2개년") ?? byType(documents, "재무제표 2개년");

  const businessNumber = findField(business, "사업자번호")?.value;
  const vatBusinessNumber = findField(vat, "사업자번호")?.value;
  const representative = findField(business, "대표자명")?.value;
  const nationalName = findField(nationalTax, "납세자명")?.value;
  const localName = findField(localTax, "납세자명")?.value;
  const businessAddress = findField(business, "사업장 주소")?.value;
  const leaseAddress = findField(lease, "소재지")?.value;
  const nationalExpiry = findField(nationalTax, "유효기간")?.value;
  const localExpiry = findField(localTax, "유효기간")?.value;
  const revenueDelta = findField(finance, "매출 증감률")?.value;
  const debtRatio = findField(finance, "부채비율")?.value;
  const today = todayYmd();

  const rules = [];

  if (isMissing(businessNumber) || isMissing(vatBusinessNumber)) {
    rules.push(makeRule("business-number", "yellow", "사업자번호 정합성 자료 부족", "사업자등록증 또는 부가세 증명에서 사업자번호를 충분히 추출하지 못했습니다.", "사업자등록증/부가세 p.1", "원문 OCR 또는 수동 입력으로 재검증"));
  } else if (normalizeDigits(businessNumber) === normalizeDigits(vatBusinessNumber)) {
    rules.push(makeRule("business-number", "green", "사업자번호 정합성 일치", "사업자등록증과 부가세 증명의 사업자번호가 일치합니다.", "사업자등록증 p.1, 부가세 p.1", "추가 조치 없음"));
  } else {
    rules.push(makeRule("business-number", "red", "사업자번호 정합성 불일치", "부가가치세 과세표준증명의 사업자번호가 사업자등록증과 다릅니다.", "부가세 p.1 사업자번호", "원문 대조 후 고객 재전송 여부 확인"));
  }

  if (isMissing(representative) || isMissing(nationalName) || isMissing(localName)) {
    rules.push(makeRule("representative", "yellow", "대표자명/납세자명 자료 부족", "대표자명 또는 납세자명을 일부 문서에서 추출하지 못했습니다.", "사업자등록증/납세증명서 p.1", "누락 필드 수동 확인"));
  } else if (representative === nationalName && representative === localName) {
    rules.push(makeRule("representative", "green", "대표자명/납세자명 일치", "사업자등록증 대표자명과 국세·지방세 납세자명이 일치합니다.", "사업자등록증 p.1, 납세증명서 p.1", "추가 조치 없음"));
  } else {
    rules.push(makeRule("representative", "red", "대표자명/납세자명 불일치", "사업자등록증 대표자명과 납세자명이 일치하지 않습니다.", "사업자등록증 p.1, 납세증명서 p.1", "원문 대조 및 고객 확인"));
  }

  if (isMissing(businessAddress) || isMissing(leaseAddress)) {
    rules.push(makeRule("address", "yellow", "주소/소재지 자료 부족", "사업자등록증 주소 또는 임대차계약서 소재지를 추출하지 못했습니다.", "사업자등록증 p.1, 임대차계약서 p.2", "소재지 OCR 재확인"));
  } else if (normalizeAddress(businessAddress) === normalizeAddress(leaseAddress)) {
    rules.push(makeRule("address", "green", "주소/소재지 일치", "사업자등록증 주소와 임대차계약서 소재지가 정규화 후 일치합니다.", "사업자등록증 p.1, 임대차계약서 p.2", "원문 근거 링크 확인"));
  } else {
    rules.push(makeRule("address", "yellow", "주소/소재지 불일치 가능성", "사업자등록증 주소와 임대차계약서 소재지가 다르게 추출되었습니다.", "사업자등록증 p.1, 임대차계약서 p.2", "소재지 변경 여부 확인"));
  }

  if (isMissing(nationalExpiry)) {
    rules.push(makeRule("national-tax", "yellow", "국세 납세증명서 유효기간 자료 부족", "국세 납세증명서 유효기간을 추출하지 못했습니다.", "국세 p.1 유효기간", "발급본 재확인"));
  } else if (String(nationalExpiry) >= today) {
    rules.push(makeRule("national-tax", "green", "국세 납세증명서 유효", `유효기간 ${nationalExpiry}이 현재일 ${today} 이후입니다.`, "국세 p.1 유효기간", "추가 조치 없음"));
  } else {
    rules.push(makeRule("national-tax", "red", "국세 납세증명서 유효기간 만료", `유효기간 ${nationalExpiry}이 현재일 ${today} 이후가 아닙니다.`, "국세 p.1 유효기간", "재발급 요청 필요"));
  }

  if (isMissing(localExpiry)) {
    rules.push(makeRule("local-tax", "yellow", "지방세 납세증명서 유효기간 자료 부족", "지방세 납세증명서 유효기간을 추출하지 못했습니다.", "지방세 p.1 유효기간", "발급본 재확인"));
  } else if (String(localExpiry) >= today) {
    rules.push(makeRule("local-tax", "green", "지방세 납세증명서 유효", `유효기간 ${localExpiry}이 현재일 ${today} 이후입니다.`, "지방세 p.1 유효기간", "추가 조치 없음"));
  } else {
    rules.push(makeRule("local-tax", "red", "지방세 납세증명서 유효기간 만료", `유효기간 ${localExpiry}이 현재일 ${today} 이후가 아닙니다.`, "지방세 p.1 유효기간", "재발급 요청 완료 체크 필요"));
  }

  const revenueValue = percentToNumber(revenueDelta);
  if (Number.isNaN(revenueValue)) {
    rules.push(makeRule("revenue", "yellow", "매출 추세 자료 부족", "최근 2개년 매출액 또는 매출 증감률을 계산하지 못했습니다.", "재무제표 p.3 손익계산서", "재무제표 OCR/입력값 확인"));
  } else if (revenueValue <= -20) {
    rules.push(makeRule("revenue", "yellow", "매출 급감 경고", `최근 매출 증감률이 ${revenueDelta}로 설정 임계값 -20%를 초과합니다.`, "재무제표 p.3 손익계산서", "영업 현황 메모 확인"));
  } else {
    rules.push(makeRule("revenue", "green", "매출 추세 정상 범위", `최근 매출 증감률 ${revenueDelta}가 내부 임계값 안에 있습니다.`, "재무제표 p.3 손익계산서", "추가 조치 없음"));
  }

  const debtValue = percentToNumber(debtRatio);
  if (Number.isNaN(debtValue)) {
    rules.push(makeRule("debt", "yellow", "부채비율 자료 부족", "부채비율을 추출하지 못했습니다.", "재무제표 p.2 재무상태표", "재무제표 OCR/입력값 확인"));
  } else if (debtValue > 200) {
    rules.push(makeRule("debt", "yellow", "부채비율 경고", `부채비율 ${debtRatio}로 내부 경고 임계값 200%를 초과합니다.`, "재무제표 p.2 재무상태표", "재무 경고 의견 기재"));
  } else {
    rules.push(makeRule("debt", "green", "부채비율 정상 범위", `부채비율 ${debtRatio}가 내부 임계값 안에 있습니다.`, "재무제표 p.2 재무상태표", "추가 조치 없음"));
  }

  return rules;
}

function applyDocumentSeverity(documents, rules) {
  const redEvidence = rules.filter((rule) => rule.severity === "red").map((rule) => rule.evidence);
  const yellowEvidence = rules.filter((rule) => rule.severity === "yellow").map((rule) => rule.evidence);
  return documents.map((document) => {
    const text = `${document.type} ${document.label} ${document.fields.map((item) => `${item.label} ${item.evidence}`).join(" ")}`;
    if (redEvidence.some((item) => text.includes(item.split(" ")[0]))) {
      return { ...document, severity: "red", status: document.status === "미분류/미지원" ? document.status : "재요청" };
    }
    if (yellowEvidence.some((item) => text.includes(item.split(" ")[0])) || document.severity === "yellow") {
      return { ...document, severity: "yellow", status: document.status === "완료" ? "확인 필요" : document.status };
    }
    return document;
  });
}

function inferCaseInfo(documents) {
  const business = byType(documents, "사업자등록증");
  return {
    companyName: findField(business, "상호")?.value || "검토 기업",
    representative: findField(business, "대표자명")?.value || "미확인",
    businessNumber: findField(business, "사업자번호")?.value || "미확인",
    loanPurpose: "운전자금 3억",
    owner: "김민준",
  };
}

function summarizeCounts(rules) {
  return {
    red: rules.filter((rule) => rule.severity === "red").length,
    yellow: rules.filter((rule) => rule.severity === "yellow").length,
    green: rules.filter((rule) => rule.severity === "green").length,
  };
}

async function createReview({ documents, actor = "김민준", mode = "upload" }) {
  const id = randomUUID();
  const rules = evaluateRules(documents);
  const review = {
    id,
    mode,
    stage: "verified",
    reportStatus: "ready",
    createdAt: nowIso(),
    updatedAt: nowIso(),
    caseInfo: inferCaseInfo(documents),
    documents: applyDocumentSeverity(documents, rules),
    rules,
    checklist: defaultChecklist.map((item) => ({ ...item })),
    artifacts: [],
    auditEvents: [
      audit(mode === "sample" ? "샘플 분석" : "업로드", actor, `${documents.length}개 문서 분석 파이프라인 실행`),
      audit("분류/OCR", actor, "문서 분류, 텍스트 추출, 필드 구조화 완료"),
      audit("정합성 검증", actor, `결정론적 룰 ${rules.length}개 실행`),
    ],
  };
  db.reviews[id] = review;
  await saveDb();
  return review;
}

async function createReviewFromFiles(files) {
  const documents = await Promise.all(files.map(analyzeUpload));
  return createReview({ documents, mode: "upload" });
}

function tableCell(text, bold = false) {
  return new TableCell({
    children: [new Paragraph({ children: [new TextRun({ text: String(text), bold })] })],
  });
}

async function generateDocx(review, artifactPath) {
  const counts = summarizeCounts(review.rules);
  const doc = new Document({
    sections: [
      {
        children: [
          new Paragraph({ text: "여신 사전 검토 자동 보고서", heading: HeadingLevel.TITLE }),
          new Paragraph({ text: requiredDisclaimer }),
          new Paragraph({ text: "기업 기본정보", heading: HeadingLevel.HEADING_1 }),
          new Table({
            width: { size: 100, type: WidthType.PERCENTAGE },
            rows: [
              new TableRow({ children: [tableCell("기업명", true), tableCell(review.caseInfo.companyName), tableCell("대표자", true), tableCell(review.caseInfo.representative)] }),
              new TableRow({ children: [tableCell("사업자번호", true), tableCell(review.caseInfo.businessNumber), tableCell("검토 목적", true), tableCell(review.caseInfo.loanPurpose)] }),
            ],
          }),
          new Paragraph({ text: "신호등 요약", heading: HeadingLevel.HEADING_1 }),
          new Paragraph({ text: `위험 ${counts.red}건, 주의 ${counts.yellow}건, 정상 ${counts.green}건` }),
          new Paragraph({ text: "검증 결과", heading: HeadingLevel.HEADING_1 }),
          ...review.rules.map((rule) => new Paragraph({ text: `[${rule.severity.toUpperCase()}] ${rule.title} - ${rule.detail} (${rule.evidence})` })),
          new Paragraph({ text: "담당자 최종 확인 메모", heading: HeadingLevel.HEADING_1 }),
          new Paragraph({ text: "AI 추출값과 검증 결과는 담당자 검토를 보조하는 초안입니다. 원문 근거 확인 후 내부 여신 기준에 따라 최종 판단하십시오." }),
        ],
      },
    ],
  });
  await fs.writeFile(artifactPath, await Packer.toBuffer(doc));
}

async function generateXlsx(review, artifactPath) {
  const workbook = new ExcelJS.Workbook();
  workbook.creator = "Modaly Credit Review";
  workbook.created = new Date();

  const ruleSheet = workbook.addWorksheet("검증 결과");
  ruleSheet.columns = [
    { header: "상태", key: "severity", width: 12 },
    { header: "룰", key: "title", width: 28 },
    { header: "상세", key: "detail", width: 60 },
    { header: "근거", key: "evidence", width: 32 },
    { header: "담당자 조치", key: "ownerAction", width: 36 },
  ];
  ruleSheet.addRows(review.rules);
  ruleSheet.getRow(1).font = { bold: true };

  const fieldSheet = workbook.addWorksheet("추출 필드");
  fieldSheet.columns = [
    { header: "파일명", key: "fileName", width: 30 },
    { header: "문서유형", key: "type", width: 28 },
    { header: "필드", key: "label", width: 22 },
    { header: "값", key: "value", width: 34 },
    { header: "신뢰도", key: "confidence", width: 12 },
    { header: "근거", key: "evidence", width: 28 },
    { header: "bbox", key: "bbox", width: 18 },
  ];
  for (const document of review.documents) {
    for (const item of document.fields) {
      fieldSheet.addRow({ fileName: document.fileName, type: document.type, ...item });
    }
  }
  fieldSheet.getRow(1).font = { bold: true };

  const auditSheet = workbook.addWorksheet("감사 로그");
  auditSheet.columns = [
    { header: "시각", key: "time", width: 24 },
    { header: "이벤트", key: "event", width: 18 },
    { header: "담당자", key: "actor", width: 16 },
    { header: "상세", key: "detail", width: 64 },
  ];
  auditSheet.addRows(review.auditEvents);
  auditSheet.getRow(1).font = { bold: true };

  await workbook.xlsx.writeFile(artifactPath);
}

async function generatePdf(review, artifactPath) {
  await new Promise((resolve, reject) => {
    const pdf = new PDFDocument({ margin: 44, size: "A4" });
    const stream = createWriteStream(artifactPath);
    stream.on("finish", resolve);
    stream.on("error", reject);
    pdf.pipe(stream);

    const fontPath = process.env.WINDIR ? path.join(process.env.WINDIR, "Fonts", "malgun.ttf") : "";
    if (fontPath && existsSync(fontPath)) {
      pdf.registerFont("kr", fontPath);
      pdf.font("kr");
    }

    pdf.fontSize(18).text("담당자 체크리스트", { underline: true });
    pdf.moveDown(0.5);
    pdf.fontSize(10).fillColor("#d13f3f").text(requiredDisclaimer);
    pdf.moveDown(1);
    pdf.fillColor("#172033").fontSize(12).text(`검토 기업: ${review.caseInfo.companyName}`);
    pdf.text(`사업자번호: ${review.caseInfo.businessNumber}`);
    pdf.moveDown(1);
    for (const item of review.checklist) {
      pdf.text(`${item.checked ? "[x]" : "[ ]"} ${item.label}`);
    }
    pdf.moveDown(1);
    pdf.fontSize(13).text("오류 및 주의 항목");
    for (const rule of review.rules.filter((item) => item.severity !== "green")) {
      pdf.fontSize(10).text(`- [${rule.severity}] ${rule.title}: ${rule.detail}`);
      pdf.fontSize(9).fillColor("#52627a").text(`  근거: ${rule.evidence}`);
      pdf.fillColor("#172033");
    }
    pdf.end();
  });
}

async function generateArtifacts(review) {
  const dir = path.join(reportRoot, review.id);
  await fs.mkdir(dir, { recursive: true });
  const date = todayYmd().replaceAll("-", "");
  const company = safeName(review.caseInfo.companyName).slice(0, 28);
  const paths = {
    word: path.join(dir, `여신검토_${company}_${date}.docx`),
    excel: path.join(dir, `여신검토_${company}_${date}.xlsx`),
    checklist: path.join(dir, `체크리스트_${company}_${date}.pdf`),
  };

  await generateDocx(review, paths.word);
  await generateXlsx(review, paths.excel);
  await generatePdf(review, paths.checklist);

  return [
    {
      id: "word",
      fileName: path.basename(paths.word),
      label: "Word 보고서 초안",
      mimeType: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      path: paths.word,
      createdAt: nowIso(),
    },
    {
      id: "excel",
      fileName: path.basename(paths.excel),
      label: "Excel 산출표",
      mimeType: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
      path: paths.excel,
      createdAt: nowIso(),
    },
    {
      id: "checklist",
      fileName: path.basename(paths.checklist),
      label: "오류/누락 체크리스트 PDF",
      mimeType: "application/pdf",
      path: paths.checklist,
      createdAt: nowIso(),
    },
  ];
}

function publicReview(review) {
  return {
    ...review,
    artifacts: review.artifacts.map(({ path: _path, ...artifact }) => artifact),
  };
}

function getReview(req, res) {
  const review = db.reviews[req.params.id];
  if (!review) {
    res.status(404).json({ message: "검토 건을 찾을 수 없습니다." });
    return null;
  }
  return review;
}

const storage = multer.diskStorage({
  destination(req, _file, callback) {
    if (!req.reviewUploadId) req.reviewUploadId = randomUUID();
    const destination = path.join(uploadRoot, req.reviewUploadId);
    mkdirSync(destination, { recursive: true });
    callback(null, destination);
  },
  filename(_req, file, callback) {
    callback(null, `${Date.now()}-${safeName(file.originalname)}`);
  },
});

const upload = multer({
  storage,
  limits: {
    files: 20,
    fileSize: 50 * 1024 * 1024,
  },
});

const app = express();
app.use(cors({ origin: true }));
app.use(express.json({ limit: "2mb" }));

app.get("/api/health", (_req, res) => {
  res.json({ ok: true, service: "credit-review-api", time: nowIso() });
});

app.get("/api/reviews", (_req, res) => {
  const reviews = Object.values(db.reviews)
    .sort((a, b) => String(b.createdAt).localeCompare(String(a.createdAt)))
    .map((review) => ({
      id: review.id,
      companyName: review.caseInfo.companyName,
      businessNumber: review.caseInfo.businessNumber,
      stage: review.stage,
      reportStatus: review.reportStatus,
      counts: summarizeCounts(review.rules),
      createdAt: review.createdAt,
      updatedAt: review.updatedAt,
    }));
  res.json({ reviews });
});

app.get("/api/reviews/:id", (req, res) => {
  const review = getReview(req, res);
  if (review) res.json(publicReview(review));
});

app.post("/api/reviews/sample", async (_req, res, next) => {
  try {
    const review = await createReview({ documents: sampleDocuments(), mode: "sample" });
    res.status(201).json(publicReview(review));
  } catch (error) {
    next(error);
  }
});

app.post("/api/reviews", upload.array("files", 20), async (req, res, next) => {
  try {
    if (!req.files?.length) {
      res.status(400).json({ message: "업로드할 파일을 선택해 주세요." });
      return;
    }
    const review = await createReviewFromFiles(req.files);
    res.status(201).json(publicReview(review));
  } catch (error) {
    next(error);
  }
});

app.patch("/api/reviews/:id/documents/:documentId/classification", async (req, res) => {
  const review = getReview(req, res);
  if (!review) return;
  const document = review.documents.find((item) => item.id === req.params.documentId);
  if (!document) {
    res.status(404).json({ message: "문서를 찾을 수 없습니다." });
    return;
  }
  const nextLabel = docTypeLabels.includes(req.body.label) ? req.body.label : "미분류";
  document.label = nextLabel;
  document.type = nextLabel === "재무제표 2개년" ? "재무제표 최근 2개년" : nextLabel;
  document.status = "확인 필요";
  document.severity = "yellow";
  review.rules = evaluateRules(review.documents);
  review.updatedAt = nowIso();
  review.auditEvents.unshift(audit("분류 변경", "김민준", `${document.fileName} 문서 유형을 ${nextLabel}(으)로 변경`));
  await saveDb();
  res.json(publicReview(review));
});

app.patch("/api/reviews/:id/documents/:documentId/fields/:fieldId", async (req, res) => {
  const review = getReview(req, res);
  if (!review) return;
  const document = review.documents.find((item) => item.id === req.params.documentId);
  const item = document?.fields.find((candidate) => candidate.id === req.params.fieldId);
  if (!document || !item) {
    res.status(404).json({ message: "필드를 찾을 수 없습니다." });
    return;
  }
  const before = item.value;
  item.value = String(req.body.value ?? item.value);
  item.confidence = 100;
  item.severity = "green";
  review.rules = evaluateRules(review.documents);
  review.updatedAt = nowIso();
  review.auditEvents.unshift(audit("필드 수정", "김민준", `${document.fileName} ${item.label}: "${before}" → "${item.value}"`));
  await saveDb();
  res.json(publicReview(review));
});

app.patch("/api/reviews/:id/checklist/:itemId", async (req, res) => {
  const review = getReview(req, res);
  if (!review) return;
  const item = review.checklist.find((candidate) => candidate.id === req.params.itemId);
  if (!item) {
    res.status(404).json({ message: "체크리스트 항목을 찾을 수 없습니다." });
    return;
  }
  item.checked = Boolean(req.body.checked);
  review.updatedAt = nowIso();
  review.auditEvents.unshift(audit("체크리스트", "김민준", `${item.label}: ${item.checked ? "완료" : "미완료"}`));
  await saveDb();
  res.json(publicReview(review));
});

app.post("/api/reviews/:id/reports", async (req, res, next) => {
  try {
    const review = getReview(req, res);
    if (!review) return;
    review.reportStatus = "generating";
    review.stage = "report";
    review.updatedAt = nowIso();
    await saveDb();

    review.artifacts = await generateArtifacts(review);
    review.reportStatus = "done";
    review.auditEvents.unshift(audit("보고서 생성", "김민준", "Word/Excel 초안 및 체크리스트 PDF 생성"));
    review.updatedAt = nowIso();
    await saveDb();
    res.json(publicReview(review));
  } catch (error) {
    next(error);
  }
});

app.get("/api/reviews/:id/artifacts/:artifactId", async (req, res) => {
  const review = getReview(req, res);
  if (!review) return;
  const artifact = review.artifacts.find((candidate) => candidate.id === req.params.artifactId);
  if (!artifact || !existsSync(artifact.path)) {
    res.status(404).json({ message: "다운로드 파일을 찾을 수 없습니다." });
    return;
  }
  review.auditEvents.unshift(audit("다운로드", "김민준", `${artifact.fileName} 다운로드`));
  review.updatedAt = nowIso();
  await saveDb();
  res.download(artifact.path, artifact.fileName);
});

app.use((error, _req, res, _next) => {
  if (error instanceof multer.MulterError) {
    res.status(400).json({ message: `업로드 오류: ${error.message}` });
    return;
  }
  console.error(error);
  res.status(500).json({ message: "서버 처리 중 오류가 발생했습니다." });
});

await loadDb();
app.listen(PORT, "127.0.0.1", () => {
  console.log(`Credit review API listening on http://127.0.0.1:${PORT}`);
});
