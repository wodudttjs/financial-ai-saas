import {
  AlertTriangle,
  ArrowRight,
  BadgeCheck,
  Banknote,
  Bell,
  Building2,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  CircleHelp,
  ClipboardCheck,
  CloudUpload,
  Database,
  Download,
  FileCheck2,
  FileCog,
  FileSearch,
  FileSpreadsheet,
  FileX2,
  Files,
  History,
  KeyRound,
  LayoutDashboard,
  ListChecks,
  LockKeyhole,
  LogIn,
  PanelLeft,
  PenLine,
  Search,
  Settings,
  ShieldCheck,
  Sparkles,
  Timer,
  TriangleAlert,
  UserPlus,
} from "lucide-react";
import { type CSSProperties, type FormEvent, useEffect, useMemo, useRef, useState } from "react";
import { sanitizeFilesForUpload } from "./pii";

type Severity = "green" | "yellow" | "red";
type StageStatus = "complete" | "active" | "queued";
type ViewId = "home" | "new" | "cases" | "ocr" | "rules" | "checklist" | "report" | "audit" | "api" | "organization" | "admin" | "settings";

type Stage = {
  id: string;
  label: string;
  short: string;
  status: StageStatus;
};

type FieldEvidence = {
  id?: string;
  label: string;
  value: string;
  normalizedValue?: string;
  evidence: string;
  confidence: number;
  bbox: string;
  severity: Severity;
  page?: number;
  bboxX?: number;
  bboxY?: number;
  bboxWidth?: number;
  bboxHeight?: number;
  sourceText?: string;
  bboxSource?: "upstage" | "heuristic" | "none" | string;
  needsHumanReview?: boolean;
  editedBy?: string | null;
  editedAt?: string | null;
};

type ReviewDocument = {
  id?: string;
  type: string;
  fileName: string;
  mimeType?: string;
  sourceUrl?: string;
  sourceAvailable?: boolean;
  sourceUnavailableReason?: string;
  label: string;
  confidence: number;
  status: "완료" | "확인 필요" | "재요청" | "미분류/미지원";
  severity: Severity;
  previewText?: string;
  fields: FieldEvidence[];
};

type RuleResult = {
  id: string;
  severity: Severity;
  title: string;
  detail: string;
  evidence: string;
  ownerAction: string;
  scoreImpact?: number;
};

type ChecklistItem = {
  id: string;
  label: string;
  checked: boolean;
};

type AuditEvent = {
  id?: string;
  time: string;
  event: string;
  actor: string;
  detail: string;
};

type ReportArtifact = {
  id: string;
  fileName: string;
  label: string;
  mimeType?: string;
  createdAt?: string;
};

type BackendReview = {
  id: string;
  stage: string;
  reportStatus: "ready" | "generating" | "done";
  plan: "FREE" | "PRO" | "BUSINESS" | "ENTERPRISE";
  piiRedactionCount: number;
  caseInfo: {
    companyName: string;
    representative: string;
    businessNumber: string;
    loanPurpose: string;
    owner: string;
  };
  documents: ReviewDocument[];
  rules: RuleResult[];
  checklist: ChecklistItem[];
  auditEvents: AuditEvent[];
  artifacts: ReportArtifact[];
};

type ConfidenceBreakdown = {
  overall: number;
  classification: number;
  ocrFields: number;
  criticalRules: number;
  evidence: number;
  report: number;
  securityAudit: number;
  reasons: string[];
};

type QualityResponse = {
  ocrScore: number;
  ruleScore: number;
  overallScore: number;
  severity: Severity;
  mode?: "single_document" | "package" | string;
  missingDocuments?: string[];
  blockingRules?: string[];
  metrics: { label: string; score: number; severity: Severity; detail: string }[];
};

type ReviewCaseSummary = {
  id: string;
  companyName: string;
  businessNumber: string;
  stage: string;
  approvalStatus: string;
  reportStatus: string;
  severity: Severity;
  overallScore: number;
  documentCount: number;
  issueCount: number;
  assignee: string;
  approver: string;
  apiRequestId: string;
  createdAt: string;
  updatedAt: string;
};

type OperationsOverview = {
  pendingReviews: number;
  redYellowQueue: number;
  slaDelayed: number;
  monthlyUsage: number;
  ocrFailureRate: number;
  recentCases: ReviewCaseSummary[];
  recentAudit: AuditEvent[];
};

type UsageResponse = {
  organizationName: string;
  plan: BackendReview["plan"];
  yearMonth: string;
  reviewCount: number;
  downloadCount: number;
  apiCalls: number;
  reportGenerations: number;
  monthlyQuota: number;
  overageUnitPriceKrw: number;
  remainingQuota: number;
  recentEvents: { eventType: string; quantity: number; apiRequestId: string; createdAt: string }[];
};

type ApiClient = {
  id: string;
  name: string;
  keyPrefix: string;
  status: string;
  createdAt: string;
  lastUsedAt?: string | null;
};

type WebhookEndpoint = {
  id: string;
  url: string;
  enabled: boolean;
  createdAt: string;
  lastTestedAt?: string | null;
  lastTestStatus?: string | null;
};

type TenantPolicy = {
  retentionDays: number;
  requireApprovalBeforeDownload: boolean;
  piiPreviewAllowed: boolean;
  webhookEnabled: boolean;
};

type AuthUser = {
  id: string;
  email: string;
  role: string;
  organizationName: string;
  plan: BackendReview["plan"];
};

type LoginResponse = {
  token: string;
  user: AuthUser;
};

const stageTemplates = [
  { id: "upload", label: "파일 업로드", short: "업로드" },
  { id: "ocr", label: "OCR 추출", short: "OCR" },
  { id: "structure", label: "필드 구조화", short: "구조화" },
  { id: "rules", label: "룰 검증", short: "룰" },
  { id: "approval", label: "담당자 확인", short: "확인" },
  { id: "report", label: "보고서 생성", short: "보고서" },
];

const AUTO_DOCUMENT_TYPE = "AI 자동 판별";

const documentTypeOptions = [
  AUTO_DOCUMENT_TYPE,
  "사업자등록증",
  "부가가치세 과세표준증명",
  "국세 납세증명서",
  "지방세 납세증명서",
  "임대차계약서",
  "재무제표 2개년",
  "미분류",
];

const requiredDocumentTypes = [
  "사업자등록증",
  "부가가치세 과세표준증명",
  "국세 납세증명서",
  "지방세 납세증명서",
  "임대차계약서",
  "재무제표 2개년",
];

const emptyCaseInfo = {
  companyName: "검토 대기",
  representative: "미확인",
  businessNumber: "미확인",
  loanPurpose: "검토 메모 없음",
  owner: "담당자",
};

function buildStages(activeStep: number): Stage[] {
  return stageTemplates.map((stage, index) => ({
    ...stage,
    status: index < activeStep ? "complete" : index === activeStep ? "active" : "queued",
  }));
}

function severityLabel(severity: Severity) {
  if (severity === "red") return "위험";
  if (severity === "yellow") return "주의";
  return "정상";
}

function clampScore(score: number) {
  return Math.max(0, Math.min(100, Math.round(score)));
}

function averageScore(scores: number[], fallback = 0) {
  if (!scores.length) return fallback;
  return clampScore(scores.reduce((sum, score) => sum + score, 0) / scores.length);
}

function isMissingValue(value?: string) {
  const normalized = (value ?? "").trim().toLowerCase();
  return (
    !normalized ||
    normalized === "n/a" ||
    normalized.includes("미확인") ||
    normalized.includes("미분류") ||
    normalized.includes("재업로드") ||
    normalized.includes("지원하지 않는")
  );
}

function confidenceTone(score: number): Severity {
  if (score < 70) return "red";
  if (score < 85) return "yellow";
  return "green";
}

function adjustedFieldScore(field: FieldEvidence) {
  if (isMissingValue(field.value)) return Math.min(field.confidence, 35);
  if (field.needsHumanReview) return Math.min(field.confidence, 72);
  if (field.severity === "red") return Math.min(field.confidence, 45);
  if (field.severity === "yellow") return Math.min(field.confidence, 78);
  return clampScore(field.confidence);
}

function documentClassificationScore(document: ReviewDocument) {
  const missingCount = document.fields.filter((field) => isMissingValue(field.value)).length;
  const missingRatio = document.fields.length ? missingCount / document.fields.length : 1;
  let score = document.confidence;
  if (document.label.includes("미분류") || document.status.includes("미분류")) score = Math.min(score, 42);
  if (missingRatio >= 0.7) score = Math.min(score, 55);
  else if (missingRatio >= 0.4) score = Math.min(score, 72);
  if (document.severity === "red") score = Math.min(score, 55);
  if (document.severity === "yellow") score = Math.min(score, 82);
  return clampScore(score);
}

function documentEvidenceScore(document: ReviewDocument) {
  return averageScore(
    document.fields.map((field) => {
      if (isMissingValue(field.value)) return 35;
      const hasPage = field.evidence?.trim() || field.bbox?.startsWith("p.");
      const hasBbox = hasUsableBbox(field);
      if (!hasPage && !hasBbox) return 45;
      if (!hasBbox || field.bboxSource === "none") return 52;
      if (field.bboxSource === "heuristic") return Math.min(adjustedFieldScore(field), 82);
      if (field.bbox?.startsWith("rule:")) return 82;
      return adjustedFieldScore(field);
    }),
    documentClassificationScore(document),
  );
}

function documentOcrScore(document: ReviewDocument) {
  return averageScore(document.fields.map(adjustedFieldScore), documentClassificationScore(document));
}

function documentCompositeScore(document: ReviewDocument) {
  return clampScore(documentClassificationScore(document) * 0.25 + documentOcrScore(document) * 0.5 + documentEvidenceScore(document) * 0.25);
}

function calculateConfidenceBreakdown(
  documents: ReviewDocument[],
  rules: RuleResult[],
  artifacts: ReportArtifact[],
  reportStatus: BackendReview["reportStatus"],
  auditEvents: AuditEvent[],
  checklistItems: ChecklistItem[],
  piiRedactionCount: number,
): ConfidenceBreakdown {
  const allFields = documents.flatMap((document) => document.fields);
  const criticalFieldPattern = /사업자번호|대표자|납세자|유효기간|체납|주소|소재지|매출|부채|부채비율|자본|자산/;
  const criticalFields = allFields.filter((field) => criticalFieldPattern.test(field.label));
  const classification = averageScore(documents.map(documentClassificationScore), 0);
  const ocrFields = averageScore(allFields.map(adjustedFieldScore), 0);
  const ruleScore = averageScore(
    rules.map((rule) => (rule.severity === "green" ? 100 : rule.severity === "yellow" ? 55 : 20)),
    0,
  );
  const criticalFieldScore = averageScore((criticalFields.length ? criticalFields : allFields).map(adjustedFieldScore), ocrFields);
  const criticalRules = averageScore([ruleScore, criticalFieldScore].filter((score) => score > 0), ruleScore || criticalFieldScore);
  const evidence = averageScore(documents.map(documentEvidenceScore), 0);
  const report = reportStatus === "done" ? Math.min(98, Math.round((artifacts.length / 3) * 100)) : reportStatus === "generating" ? 55 : 0;
  const securityChecks = [
    auditEvents.length > 0,
    auditEvents.some((event) => event.event.includes("업로드") || event.detail.includes("업로드")),
    typeof piiRedactionCount === "number",
    checklistItems.length > 0,
    checklistItems.some((item) => item.checked),
  ];
  const securityAudit = clampScore((securityChecks.filter(Boolean).length / securityChecks.length) * 100);
  const overall = clampScore(
    classification * 0.1 +
      ocrFields * 0.25 +
      criticalRules * 0.3 +
      evidence * 0.15 +
      report * 0.1 +
      securityAudit * 0.1,
  );
  const reasons = [
    classification < 85 ? "문서 분류 결과가 필드 누락 비율 때문에 보정되었습니다." : "",
    ocrFields < 85 ? "OCR 필드 추출값 중 미확인 또는 담당자 확인 필요 항목이 있습니다." : "",
    criticalRules < 85 ? "핵심 검증 룰에 주의/위험 또는 핵심 필드 누락이 남아 있습니다." : "",
    evidence < 85 ? "일부 필드의 원문 페이지/BBox 근거가 부족합니다." : "",
    report < 85 ? "보고서 생성 전이거나 산출물 3종이 모두 준비되지 않았습니다." : "",
    securityAudit < 85 ? "감사 로그, PII 마스킹, 체크리스트 충족률을 확인해야 합니다." : "",
  ].filter(Boolean);
  return { overall, classification, ocrFields, criticalRules, evidence, report, securityAudit, reasons };
}

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? "").replace(/\/$/, "");
const AUTH_TOKEN_KEY = "modaly.authToken";

function apiUrl(path: string) {
  if (path.startsWith("http://") || path.startsWith("https://")) return path;
  return `${API_BASE_URL}${path}`;
}

function activeStepFromStage(stage: string) {
  const normalized = stage.toUpperCase();
  if (normalized === "REPORT_READY") return 5;
  if (normalized === "VERIFIED") return 4;
  if (normalized === "STRUCTURED") return 3;
  if (normalized === "OCR_RUNNING") return 1;
  if (normalized === "MASKED") return 1;
  return 0;
}

function viewFromStep(step: number): ViewId {
  if (step <= 1) return "new";
  if (step === 3) return "rules";
  if (step === 4) return "checklist";
  if (step >= 5) return "report";
  return "ocr";
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const targetUrl = apiUrl(url);
  const requestInit = init ?? {};
  if (typeof fetch === "function") {
    const response = await fetch(targetUrl, requestInit);
    if (!response.ok) {
      const error = (await response.json().catch(() => null)) as { message?: string } | null;
      throw new Error(error?.message ?? "API 요청 처리 중 오류가 발생했습니다.");
    }
    return (await response.json()) as T;
  }

  return new Promise<T>((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.open(requestInit.method ?? "GET", targetUrl);
    const headers = requestInit.headers;
    if (headers instanceof Headers) {
      headers.forEach((value, key) => request.setRequestHeader(key, value));
    } else if (headers && !Array.isArray(headers)) {
      Object.entries(headers).forEach(([key, value]) => request.setRequestHeader(key, String(value)));
    }
    request.onload = () => {
      const data = request.responseText ? JSON.parse(request.responseText) : null;
      if (request.status >= 200 && request.status < 300) {
        resolve(data as T);
      } else {
        reject(new Error(data?.message ?? "API 요청 처리 중 오류가 발생했습니다."));
      }
    };
    request.onerror = () => reject(new Error("API 서버에 연결할 수 없습니다."));
    request.send((requestInit.body as XMLHttpRequestBodyInit | null | undefined) ?? null);
  });
}

function delay(ms: number) {
  return new Promise((resolve) => window.setTimeout(resolve, ms));
}

function saveBlob(blob: Blob, fileName: string) {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = fileName;
  anchor.click();
  URL.revokeObjectURL(url);
}

function isSupportedReviewFile(file: File) {
  const lowerName = file.name.toLowerCase();
  return (
    file.type === "application/pdf" ||
    file.type.startsWith("image/") ||
    /\.(pdf|png|jpe?g|webp|bmp)$/i.test(lowerName)
  );
}

function documentCoversType(document: ReviewDocument, requiredType: string) {
  const haystack = `${document.type} ${document.label}`.replace(/\s+/g, "");
  const normalizedRequired = requiredType.replace(/\s+/g, "");
  if (normalizedRequired.includes("재무제표")) return haystack.includes("재무제표");
  return haystack.includes(normalizedRequired);
}

function stagedFileKey(file: File) {
  return `${file.name}-${file.size}-${file.lastModified}`;
}

function bboxValues(field?: FieldEvidence) {
  if (!field) return null;
  const direct = [field.bboxX, field.bboxY, field.bboxWidth, field.bboxHeight].map((value) => Number(value ?? 0));
  if (direct[2] > 0 && direct[3] > 0) return direct;
  if (!field.bbox || field.bbox.startsWith("rule:") || field.bbox === "n/a") return null;
  const named = field.bbox.match(/x\s*[:=]?\s*(-?\d+(?:\.\d+)?).*?y\s*[:=]?\s*(-?\d+(?:\.\d+)?).*?w\s*[:=]?\s*(-?\d+(?:\.\d+)?).*?h\s*[:=]?\s*(-?\d+(?:\.\d+)?)/i);
  if (named) return named.slice(1, 5).map(Number);
  const values = field.bbox.match(/-?\d+(?:\.\d+)?/g)?.map(Number) ?? [];
  if (values.length < 4) return null;
  if (/p\s*\.?\s*\d+/i.test(field.bbox) && values.length >= 5) return values.slice(1, 5);
  return values.slice(0, 4);
}

function clampPercent(value: number, fallback = 0) {
  if (!Number.isFinite(value)) return fallback;
  const normalized = value <= 1 && value >= 0 ? value * 100 : value;
  return Math.max(0, Math.min(100, normalized));
}

function hasUsableBbox(field?: FieldEvidence) {
  const values = bboxValues(field);
  return Boolean(values && values[2] > 0 && values[3] > 0);
}

type BboxCoordinateContext = {
  width: number;
  height: number;
  maxX: number;
  maxY: number;
};

function usesPercentCoordinate(values: number[]) {
  const [x, y, width, height] = values;
  return x >= 0 && y >= 0 && width > 0 && height > 0 && x <= 100 && y <= 100 && width <= 100 && height <= 100 && x + width <= 110 && y + height <= 110;
}

function bboxVisualTone(field: FieldEvidence): "green" | "red" {
  if (field.needsHumanReview || !hasUsableBbox(field)) return "red";
  if (field.severity !== "green") return "red";
  return adjustedFieldScore(field) >= 80 ? "green" : "red";
}

function bboxStatusLabel(field?: FieldEvidence) {
  if (!field || !hasUsableBbox(field)) return "좌표 근거 없음";
  if (field.bboxSource === "upstage") return "OCR 원문 좌표";
  if (field.bboxSource === "heuristic") return "보강 좌표";
  return "좌표 확인";
}

function qualityModeLabel(mode?: string) {
  if (mode === "single_document") return "단일 문서 모드";
  if (mode === "package") return "전체 패키지 모드";
  return "검토 모드 확인 전";
}

function bboxStyle(field: FieldEvidence, context: BboxCoordinateContext): CSSProperties {
  const values = bboxValues(field) ?? [0, 0, 0, 0];
  const [x, y, width, height] = values;
  if (!usesPercentCoordinate(values)) {
    const targetAspect = context.width > 0 && context.height > 0 ? context.width / context.height : 0;
    let baseWidth = context.width;
    let baseHeight = context.height;
    if (targetAspect > 0 && (x + width > baseWidth || y + height > baseHeight)) {
      const coordinateMaxX = Math.max(context.maxX, x + width);
      const coordinateMaxY = Math.max(context.maxY, y + height);
      if (coordinateMaxX / Math.max(1, coordinateMaxY) > targetAspect) {
        baseWidth = coordinateMaxX * 1.04;
        baseHeight = baseWidth / targetAspect;
      } else {
        baseHeight = coordinateMaxY * 1.04;
        baseWidth = baseHeight * targetAspect;
      }
    }
    if (baseWidth <= 0 || baseHeight <= 0) return { visibility: "hidden" };
    const left = clampPercent((x / baseWidth) * 100);
    const top = clampPercent((y / baseHeight) * 100);
    return {
      left: `${left}%`,
      top: `${top}%`,
      width: `${Math.max(1.5, Math.min(100 - left, (width / baseWidth) * 100))}%`,
      height: `${Math.max(1.5, Math.min(100 - top, (height / baseHeight) * 100))}%`,
    };
  }
  return {
    left: `${clampPercent(x)}%`,
    top: `${clampPercent(y)}%`,
    width: `${Math.max(1.5, Math.min(100 - clampPercent(x), clampPercent(width)))}%`,
    height: `${Math.max(1.5, Math.min(100 - clampPercent(y), clampPercent(height)))}%`,
  };
}

type SourceDocumentPreviewProps = {
  document: ReviewDocument;
  selectedField?: FieldEvidence;
  onSelectField: (field: FieldEvidence) => void;
};

function SourceDocumentPreview({ document, selectedField, onSelectField }: SourceDocumentPreviewProps) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [sourceObjectUrl, setSourceObjectUrl] = useState<string | null>(null);
  const [sourceMimeType, setSourceMimeType] = useState(document.mimeType ?? "");
  const [sourceSize, setSourceSize] = useState({ width: 0, height: 0 });
  const [previewError, setPreviewError] = useState<string | null>(null);
  const selectedFieldPage = selectedField?.page && selectedField.page > 0 ? selectedField.page : 1;
  const [currentPage, setCurrentPage] = useState(selectedFieldPage);
  const [pageCount, setPageCount] = useState(1);
  const sourceUrl = document.sourceUrl ? apiUrl(document.sourceUrl) : "";
  const isPdf = (sourceMimeType || document.mimeType || "").includes("pdf") || document.fileName.toLowerCase().endsWith(".pdf");
  const visibleFields = document.fields.filter((field) => hasUsableBbox(field) && (!isPdf || (field.page ?? 1) === currentPage));
  const bboxContext = useMemo(() => {
    const extents = visibleFields
      .map(bboxValues)
      .filter((values): values is number[] => Boolean(values))
      .reduce(
        (acc, values) => ({
          maxX: Math.max(acc.maxX, values[0] + values[2]),
          maxY: Math.max(acc.maxY, values[1] + values[3]),
        }),
        { maxX: 0, maxY: 0 },
      );
    return { width: sourceSize.width, height: sourceSize.height, ...extents };
  }, [sourceSize.height, sourceSize.width, visibleFields]);

  useEffect(() => {
    setCurrentPage(selectedFieldPage);
  }, [document.id, selectedField?.id, selectedField?.label, selectedFieldPage]);

  useEffect(() => {
    let cancelled = false;
    let objectUrl: string | null = null;
    setPreviewError(null);
    setSourceObjectUrl(null);
    setSourceMimeType(document.mimeType ?? "");
    setSourceSize({ width: 0, height: 0 });
    setPageCount(1);
    if (!sourceUrl) {
      if (document.sourceUnavailableReason) {
        setPreviewError(document.sourceUnavailableReason);
        return () => {};
      }
      setPreviewError("업로드 원본 파일 URL이 없습니다.");
      return () => {};
    }

    fetch(sourceUrl)
      .then(async (response) => {
        if (!response.ok) throw new Error("원본 파일을 불러올 수 없습니다.");
        const blob = await response.blob();
        objectUrl = URL.createObjectURL(blob);
        if (!cancelled) {
          setSourceMimeType(blob.type || document.mimeType || "");
          setSourceObjectUrl(objectUrl);
        }
      })
      .catch((error) => {
        if (!cancelled) setPreviewError(error instanceof Error ? error.message : "원본 파일 미리보기에 실패했습니다.");
      });

    return () => {
      cancelled = true;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [document.id, document.mimeType, document.sourceUnavailableReason, sourceUrl]);

  useEffect(() => {
    if (!sourceObjectUrl || !isPdf) return;
    let cancelled = false;
    let renderTask: { cancel?: () => void; promise: Promise<unknown> } | null = null;

    (async () => {
      try {
        const pdfjs = await import("pdfjs-dist");
        pdfjs.GlobalWorkerOptions.workerSrc = new URL("pdfjs-dist/build/pdf.worker.mjs", import.meta.url).toString();
        const bytes = new Uint8Array(await (await fetch(sourceObjectUrl)).arrayBuffer());
        const pdf = await pdfjs.getDocument({ data: bytes }).promise;
        if (!cancelled) setPageCount(pdf.numPages);
        const safePage = Math.min(Math.max(1, currentPage), pdf.numPages);
        if (safePage !== currentPage && !cancelled) setCurrentPage(safePage);
        const page = await pdf.getPage(safePage);
        const viewport = page.getViewport({ scale: 1.45 });
        const canvas = canvasRef.current;
        const context = canvas?.getContext("2d");
        if (!canvas || !context || cancelled) return;
        canvas.width = Math.ceil(viewport.width);
        canvas.height = Math.ceil(viewport.height);
        setSourceSize({ width: canvas.width, height: canvas.height });
        renderTask = page.render({ canvas, canvasContext: context, viewport });
        await renderTask.promise;
      } catch (error) {
        if (!cancelled) setPreviewError(error instanceof Error ? error.message : "PDF 렌더링에 실패했습니다.");
      }
    })();

    return () => {
      cancelled = true;
      renderTask?.cancel?.();
    };
  }, [currentPage, isPdf, sourceObjectUrl]);

  return (
    <div className="sourcePreviewFrame">
      {sourceObjectUrl && !isPdf && (
        <img
          className="sourcePreviewImage"
          src={sourceObjectUrl}
          alt={`${document.fileName} 원본 미리보기`}
          onLoad={(event) => setSourceSize({ width: event.currentTarget.naturalWidth, height: event.currentTarget.naturalHeight })}
        />
      )}
      {sourceObjectUrl && isPdf && (
        <>
          <canvas className="sourcePreviewCanvas" ref={canvasRef} aria-label={`${document.fileName} PDF ${currentPage} page`} />
          <div className="sourcePageControls" aria-label="PDF page navigation">
            <button
              className="sourcePageButton"
              type="button"
              onClick={() => setCurrentPage((page) => Math.max(1, page - 1))}
              disabled={currentPage <= 1}
              aria-label="이전 페이지"
              title="이전 페이지"
            >
              <ChevronLeft size={18} />
            </button>
            <span>
              {currentPage} / {pageCount}
            </span>
            <button
              className="sourcePageButton"
              type="button"
              onClick={() => setCurrentPage((page) => Math.min(pageCount, page + 1))}
              disabled={currentPage >= pageCount}
              aria-label="다음 페이지"
              title="다음 페이지"
            >
              <ChevronRight size={18} />
            </button>
          </div>
        </>
      )}
      {!sourceObjectUrl && (
        <div className="sourcePreviewEmpty">
          <FileSearch size={30} />
          <strong>{previewError ?? "원본 파일을 불러오는 중입니다."}</strong>
          <span>{document.fileName}</span>
        </div>
      )}
      {sourceObjectUrl && (
        <div className="bboxLayer" aria-label="OCR 추출 영역">
          {visibleFields.map((field) => (
            <button
              className={`sourceBbox ${bboxVisualTone(field)} ${selectedField?.id === field.id || selectedField?.label === field.label ? "selected" : ""}`}
              style={bboxStyle(field, bboxContext)}
              type="button"
              onClick={() => onSelectField(field)}
              key={`${field.id ?? field.label}-${field.bbox}`}
              title={`${field.label}: ${field.value}`}
            >
              <span>{field.label}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

function App() {
  const fileInputRef = useRef<HTMLInputElement>(null);
  const landingDemoRef = useRef<HTMLElement>(null);
  const landingDiffRef = useRef<HTMLElement>(null);
  const landingSequenceRef = useRef<HTMLElement>(null);
  const [activeView, setActiveView] = useState<ViewId>("home");
  const [activeStep, setActiveStep] = useState(0);
  const [reviewId, setReviewId] = useState<string | null>(null);
  const [documents, setDocuments] = useState<ReviewDocument[]>([]);
  const [ruleResults, setRuleResults] = useState<RuleResult[]>([]);
  const [backendQuality, setBackendQuality] = useState<QualityResponse | null>(null);
  const [selectedDocument, setSelectedDocument] = useState<ReviewDocument | null>(null);
  const [selectedFieldIndex, setSelectedFieldIndex] = useState(0);
  const [selectedRule, setSelectedRule] = useState<RuleResult | null>(null);
  const [reportStatus, setReportStatus] = useState<"ready" | "generating" | "done">("ready");
  const [caseMemo, setCaseMemo] = useState("");
  const [caseInfo, setCaseInfo] = useState(emptyCaseInfo);
  const [checklistItems, setChecklistItems] = useState<ChecklistItem[]>([]);
  const [checklist, setChecklist] = useState<Record<string, boolean>>({});
  const [auditEvents, setAuditEvents] = useState<AuditEvent[]>([]);
  const [artifacts, setArtifacts] = useState<ReportArtifact[]>([]);
  const [plan, setPlan] = useState<BackendReview["plan"]>("BUSINESS");
  const [piiRedactionCount, setPiiRedactionCount] = useState(0);
  const [stagedFiles, setStagedFiles] = useState<File[]>([]);
  const [stagedFileTypes, setStagedFileTypes] = useState<Record<string, string>>({});
  const [uploadProgressLabel, setUploadProgressLabel] = useState<string | null>(null);
  const [uploadResultLabel, setUploadResultLabel] = useState<string | null>(null);
  const [busyLabel, setBusyLabel] = useState<string | null>(null);
  const [apiError, setApiError] = useState<string | null>(null);
  const [authTokenState, setAuthTokenState] = useState<string | null>("open-access");
  const [authUser, setAuthUser] = useState<AuthUser | null>({
    id: "local-open-access",
    email: "로그인 없이 사용 중",
    role: "LOCAL_REVIEWER",
    organizationName: "Local Review Workspace",
    plan: "BUSINESS",
  });
  const [authEmail, setAuthEmail] = useState("admin@modaly.local");
  const [authPassword, setAuthPassword] = useState("");
  const [authBusy, setAuthBusy] = useState(false);
  const [operationsOverview, setOperationsOverview] = useState<OperationsOverview | null>(null);
  const [reviewCases, setReviewCases] = useState<ReviewCaseSummary[]>([]);
  const [caseSearch, setCaseSearch] = useState("");
  const [usageSummary, setUsageSummary] = useState<UsageResponse | null>(null);
  const [apiClients, setApiClients] = useState<ApiClient[]>([]);
  const [lastCreatedApiKey, setLastCreatedApiKey] = useState<string | null>(null);
  const [webhookEndpoints, setWebhookEndpoints] = useState<WebhookEndpoint[]>([]);
  const [webhookUrl, setWebhookUrl] = useState("https://example.com/modaly/webhook");
  const [tenantPolicy, setTenantPolicy] = useState<TenantPolicy | null>(null);
  const [landingReveal, setLandingReveal] = useState({ demo: false, diff: false, sequence: false });

  const stages = useMemo(() => buildStages(activeStep), [activeStep]);
  const isAuthenticated = true;
  const isUploadProcessing = busyLabel === "업로드 및 분석 중";
  const selectedField = selectedDocument?.fields[selectedFieldIndex] ?? selectedDocument?.fields[0];
  const issueResults = ruleResults.filter((rule) => rule.severity !== "green");
  const checklistDone = checklistItems.filter((item) => checklist[item.id]).length;
  const counts = useMemo(
    () => ({
      red: ruleResults.filter((rule) => rule.severity === "red").length,
      yellow: ruleResults.filter((rule) => rule.severity === "yellow").length,
      green: ruleResults.filter((rule) => rule.severity === "green").length,
    }),
    [ruleResults],
  );
  const requiredDocumentStatus = useMemo(
    () =>
      requiredDocumentTypes.map((type) => {
        const document = documents.find((item) => documentCoversType(item, type));
        return {
          type,
          document,
          status: document ? document.status : "미제출",
          severity: (document?.severity ?? "yellow") as Severity,
        };
      }),
    [documents],
  );
  const missingRequiredDocuments = requiredDocumentStatus.filter((item) => !item.document);
  const packageReadiness = requiredDocumentStatus.length
    ? Math.round(((requiredDocumentStatus.length - missingRequiredDocuments.length) / requiredDocumentStatus.length) * 100)
    : 0;
  const calculatedConfidenceBreakdown = useMemo(
    () => calculateConfidenceBreakdown(documents, ruleResults, artifacts, reportStatus, auditEvents, checklistItems, piiRedactionCount),
    [documents, ruleResults, artifacts, reportStatus, auditEvents, checklistItems, piiRedactionCount],
  );
  const hasCompletedAnalysis = activeStep >= 4 || ruleResults.length > 0 || documents.some((document) => document.fields.length > 0);
  const qualityReady = Boolean(backendQuality && hasCompletedAnalysis);
  const visibleBackendQuality = qualityReady ? backendQuality : null;
  const confidenceBreakdown = useMemo(
    () =>
      visibleBackendQuality
        ? {
            ...calculatedConfidenceBreakdown,
            overall: visibleBackendQuality.overallScore,
            ocrFields: visibleBackendQuality.ocrScore,
            criticalRules: visibleBackendQuality.ruleScore,
            reasons: [
              ...visibleBackendQuality.metrics.filter((metric) => metric.severity !== "green").map((metric) => `${metric.label}: ${metric.detail}`),
              ...(visibleBackendQuality.missingDocuments?.length ? [`누락 문서: ${visibleBackendQuality.missingDocuments.join(", ")}`] : []),
              ...(visibleBackendQuality.blockingRules?.length ? [`RED 룰: ${visibleBackendQuality.blockingRules.join(", ")}`] : []),
            ],
          }
        : calculatedConfidenceBreakdown,
    [visibleBackendQuality, calculatedConfidenceBreakdown],
  );
  const selectedDocumentConfidence = useMemo(
    () =>
      selectedDocument
        ? {
            overall: documentCompositeScore(selectedDocument),
            classification: documentClassificationScore(selectedDocument),
            ocrFields: documentOcrScore(selectedDocument),
            evidence: documentEvidenceScore(selectedDocument),
          }
        : {
            overall: 0,
            classification: 0,
            ocrFields: 0,
            evidence: 0,
          },
    [selectedDocument],
  );
  const confidenceItems = [
    { label: "문서 분류 정확도", value: confidenceBreakdown.classification, weight: "10%" },
    { label: "OCR 필드 추출 정확도", value: confidenceBreakdown.ocrFields, weight: "25%" },
    { label: "핵심 검증 룰 정확도", value: confidenceBreakdown.criticalRules, weight: "30%" },
    { label: "원문 근거 정확도", value: confidenceBreakdown.evidence, weight: "15%" },
    { label: "보고서 생성 정확도", value: confidenceBreakdown.report, weight: "10%" },
    { label: "보안/감사 충족률", value: confidenceBreakdown.securityAudit, weight: "10%" },
  ];
  const displayedConfidenceItems = visibleBackendQuality
    ? [
        { label: "OCR 점수", value: visibleBackendQuality.ocrScore, weight: "40%" },
        { label: "Rule 점수", value: visibleBackendQuality.ruleScore, weight: "60%" },
        { label: "최종 신뢰도", value: visibleBackendQuality.overallScore, weight: "공식" },
        { label: "원문 근거", value: confidenceBreakdown.evidence, weight: "보조" },
      ]
    : [];
  const qualityPending = Boolean(reviewId && !qualityReady);
  const downloadItems = artifacts;
  const showWorkspace = activeView === "new" || activeView === "ocr" || activeView === "checklist";
  const operationalStats = {
    pendingReviews: operationsOverview?.pendingReviews ?? (reviewId ? 1 : 0),
    redYellowQueue: operationsOverview?.redYellowQueue ?? counts.red + counts.yellow,
    slaDelayed: operationsOverview?.slaDelayed ?? 0,
    monthlyUsage: operationsOverview?.monthlyUsage ?? usageSummary?.reviewCount ?? 0,
    ocrFailureRate: operationsOverview?.ocrFailureRate ?? 0,
  };
  const dashboardCards = [
    {
      label: "검토 대기 큐",
      value: `${operationalStats.pendingReviews}`,
      detail: "담당자 확인 전 케이스",
      icon: Files,
      tone: operationalStats.pendingReviews ? "yellow" : "green",
    },
    {
      label: "RED/YELLOW 큐",
      value: `${operationalStats.redYellowQueue}`,
      detail: counts.red ? "즉시 확인 필요" : "담당자 조치 항목",
      icon: TriangleAlert,
      tone: counts.red || operationalStats.redYellowQueue > 5 ? "red" : operationalStats.redYellowQueue ? "yellow" : "green",
    },
    {
      label: "SLA 지연",
      value: `${operationalStats.slaDelayed}`,
      detail: "24시간 이상 미승인",
      icon: FileSearch,
      tone: operationalStats.slaDelayed ? "red" : "green",
    },
    {
      label: "월 사용량",
      value: `${operationalStats.monthlyUsage}`,
      detail: usageSummary ? `${usageSummary.remainingQuota}건 잔여` : "사용량 API 대기",
      icon: FileSpreadsheet,
      tone: usageSummary && usageSummary.remainingQuota < 50 ? "yellow" : "green",
    },
  ];
  const actionItems = [
    ...missingRequiredDocuments.map((item) => ({
      id: `missing-${item.type}`,
      severity: "yellow" as Severity,
      title: `${item.type} 업로드 필요`,
      detail: "교차 검증 필수 서류가 아직 없습니다.",
      action: "새 검토에서 파일 추가",
    })),
    ...issueResults.map((rule) => ({
      id: rule.id,
      severity: rule.severity,
      title: rule.title,
      detail: rule.detail,
      action: rule.ownerAction,
    })),
  ].slice(0, 5);
  const currentProjectCards = reviewId
    ? [
        {
          name: caseInfo.companyName,
          status: stageTemplates[activeStep]?.label ?? "검토 진행",
          severity: (counts.red > 0 ? "red" : counts.yellow > 0 ? "yellow" : "green") as Severity,
          owner: caseInfo.owner,
          time: "현재 검토",
        },
      ]
    : [];
  const filteredReviewCases = reviewCases.filter((item) => {
    const needle = caseSearch.trim().toLowerCase();
    if (!needle) return true;
    return [item.companyName, item.businessNumber, item.assignee, item.approver, item.apiRequestId]
      .filter(Boolean)
      .some((value) => value.toLowerCase().includes(needle));
  });

  const openView = (view: ViewId, step?: number) => {
    setActiveView(view);
    if (typeof step === "number") setActiveStep(step);
  };

  const enterWorkspace = () => {
    openView("new", 0);
    window.scrollTo({ top: 0, behavior: "smooth" });
  };

  const loadOperations = async () => {
    try {
      const [overview, cases, usage, clients, hooks, policy] = await Promise.all([
        requestJson<OperationsOverview>("/api/operations/overview"),
        requestJson<ReviewCaseSummary[]>("/api/review-cases"),
        requestJson<UsageResponse>("/api/usage"),
        requestJson<ApiClient[]>("/api/api-clients"),
        requestJson<WebhookEndpoint[]>("/api/webhooks"),
        requestJson<TenantPolicy>("/api/tenant-policy"),
      ]);
      setOperationsOverview(overview);
      setReviewCases(cases);
      setUsageSummary(usage);
      setApiClients(clients);
      setWebhookEndpoints(hooks);
      setTenantPolicy(policy);
    } catch {
      // 운영 콘솔 API가 준비되지 않아도 핵심 검토 화면은 계속 동작해야 합니다.
    }
  };

  useEffect(() => {
    void loadOperations();
  }, []);

  useEffect(() => {
    if (activeView !== "home") return;
    setLandingReveal({ demo: false, diff: false, sequence: false });
    const targets = [landingDemoRef.current, landingDiffRef.current, landingSequenceRef.current].filter(Boolean) as HTMLElement[];
    if (!targets.length) return;
    const revealTarget = (target: HTMLElement) => {
      const key = target.getAttribute("data-reveal");
      if (key === "demo" || key === "diff" || key === "sequence") {
        setLandingReveal((current) => ({ ...current, [key]: true }));
      }
    };
    const revealVisibleTargets = () => {
      if (window.scrollY <= 36) return;
      targets.forEach((target) => {
        const rect = target.getBoundingClientRect();
        if (rect.top < window.innerHeight * 0.84 && rect.bottom > window.innerHeight * 0.18) {
          revealTarget(target);
        }
      });
    };
    const NativeIntersectionObserver = (window as Window & { IntersectionObserver?: typeof IntersectionObserver }).IntersectionObserver;
    if (!NativeIntersectionObserver) {
      window.addEventListener("scroll", revealVisibleTargets, { passive: true });
      return () => window.removeEventListener("scroll", revealVisibleTargets);
    }
    const onScroll = () => {
      revealVisibleTargets();
    };
    window.addEventListener("scroll", onScroll, { passive: true });
    if (window.scrollY > 36) {
      window.setTimeout(revealVisibleTargets, 0);
    }
    const observer = new NativeIntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting || window.scrollY <= 36) return;
          revealTarget(entry.target as HTMLElement);
          observer.unobserve(entry.target);
        });
      },
      { threshold: 0.28, rootMargin: "0px 0px -12% 0px" },
    );
    targets.forEach((target) => observer.observe(target));
    return () => {
      observer.disconnect();
      window.removeEventListener("scroll", onScroll);
    };
  }, [activeView]);

  const differentiatorCards = [
    {
      icon: ShieldCheck,
      title: "LLM이 최종 판단하지 않습니다",
      before: "일반 AI SaaS: 요약 모델이 위험도와 통과 여부를 추정",
      after: "Modaly: Java 룰 엔진이 사업자번호, 만료일, 재무 기준을 결정론적으로 판정",
    },
    {
      icon: FileSearch,
      title: "원문 좌표까지 검증합니다",
      before: "일반 AI SaaS: 추출된 텍스트와 요약 결과만 제공",
      after: "Modaly: OCR bbox를 원본 PDF/이미지에 초록/빨강 박스로 표시",
    },
    {
      icon: LockKeyhole,
      title: "개인정보 흐름을 먼저 줄입니다",
      before: "일반 AI SaaS: 원본 문서를 그대로 업로드해 후처리",
      after: "Modaly: 브라우저 PII 마스킹 후 OCR, 구조화, 감사 로그를 남김",
    },
    {
      icon: History,
      title: "담당자 승인 기반 산출물입니다",
      before: "일반 AI SaaS: AI 결과를 곧바로 보고서처럼 출력",
      after: "Modaly: 담당자 수정 이력과 승인자를 포함한 Word/Excel/PDF 초안 생성",
    },
  ];

  const openReviewCase = async (id: string) => {
    setApiError(null);
    try {
      const review = await requestJson<BackendReview>(`/api/v1/extractions/${id}`);
      applyReview(review);
      openView("ocr", 4);
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "검토 건을 불러오지 못했습니다.");
    }
  };

  const approveCurrentReview = async () => {
    if (!reviewId) {
      setApiError("승인할 검토 건을 먼저 선택해 주세요.");
      return;
    }
    setApiError(null);
    try {
      const review = await requestJson<BackendReview>(`/api/review-cases/${reviewId}/approve`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ approver: caseInfo.owner || "담당자", comment: "OCR, 룰 검증, 체크리스트 결과 확인 완료" }),
      });
      applyReview(review);
      await loadOperations();
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "담당자 승인 처리에 실패했습니다.");
    }
  };

  const createApiClient = async () => {
    setApiError(null);
    try {
      const response = await requestJson<{ id: string; name: string; apiKey: string; keyPrefix: string }>("/api/api-clients", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name: "Production API" }),
      });
      setLastCreatedApiKey(response.apiKey);
      await loadOperations();
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "API 키 생성에 실패했습니다.");
    }
  };

  const testWebhook = async () => {
    setApiError(null);
    try {
      await requestJson<{ status: string; detail: string; testedAt: string }>("/api/webhooks/test", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url: webhookUrl }),
      });
      await loadOperations();
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "웹훅 테스트에 실패했습니다.");
    }
  };

  const login = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setApiError(null);
    setAuthBusy(true);
    try {
      const response = await requestJson<LoginResponse>("/api/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: authEmail, password: authPassword }),
      });
      window.localStorage.setItem(AUTH_TOKEN_KEY, response.token);
      setAuthTokenState(response.token);
      setAuthUser(response.user);
      setPlan(response.user.plan);
      setAuthPassword("");
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "로그인에 실패했습니다.");
    } finally {
      setAuthBusy(false);
    }
  };

  const logout = () => {
    window.localStorage.removeItem(AUTH_TOKEN_KEY);
    setAuthTokenState(null);
    setAuthUser(null);
  };

  const requireAuth = () => {
    return true;
    if (isAuthenticated) return true;
    setApiError("로그인 후 업로드, 검증, 보고서 생성 기능을 사용할 수 있습니다.");
    return false;
  };

  const pollReview = async (id: string, done: (review: BackendReview) => boolean) => {
    for (let index = 0; index < 90; index += 1) {
      await delay(2000);
      const review = await requestJson<BackendReview>(`/api/reviews/${id}`);
      applyReview(review);
      if (done(review)) return review;
    }
    throw new Error("처리 상태 확인 시간이 초과되었습니다.");
  };

  const loadQuality = async (id: string) => {
    try {
      const quality = await requestJson<QualityResponse>(`/api/reviews/${id}/quality`);
      setBackendQuality(quality);
    } catch {
      setBackendQuality(null);
    }
  };

  const applyReview = (review: BackendReview) => {
    setReviewId(review.id);
    setDocuments(review.documents);
    setRuleResults(review.rules);
    setChecklistItems(review.checklist);
    setChecklist(Object.fromEntries(review.checklist.map((item) => [item.id, item.checked])));
    setAuditEvents(review.auditEvents);
    setArtifacts(review.artifacts);
    setReportStatus(review.reportStatus);
    setPlan(review.plan);
    setPiiRedactionCount(review.piiRedactionCount);
    setCaseInfo(review.caseInfo);
    setSelectedDocument(review.documents[0] ?? null);
    setSelectedFieldIndex(0);
    setSelectedRule(review.rules[0] ?? null);
    setActiveStep(activeStepFromStage(review.stage));
    void loadQuality(review.id);
    void loadOperations();
  };

  const selectFiles = (fileList: FileList | null) => {
    if (!fileList?.length) return;
    const nextFiles = Array.from(fileList);
    const unsupportedFiles = nextFiles.filter((file) => !isSupportedReviewFile(file));
    setApiError(null);
    setUploadResultLabel(null);
    if (unsupportedFiles.length) {
      setStagedFiles([]);
      setApiError(`검토 문서는 PDF 또는 이미지 파일만 업로드할 수 있습니다: ${unsupportedFiles.map((file) => file.name).join(", ")}`);
      if (fileInputRef.current) fileInputRef.current.value = "";
      return;
    }
    setStagedFiles(nextFiles);
    setStagedFileTypes((current) => {
      const nextTypes: Record<string, string> = {};
      nextFiles.forEach((file) => {
        nextTypes[stagedFileKey(file)] = current[stagedFileKey(file)] ?? AUTO_DOCUMENT_TYPE;
      });
      return nextTypes;
    });
    setActiveView("new");
    setActiveStep(0);
    if (fileInputRef.current) fileInputRef.current.value = "";
  };

  const setStagedFileType = (file: File, documentType: string) => {
    setStagedFileTypes((current) => ({
      ...current,
      [stagedFileKey(file)]: documentType,
    }));
  };

  const uploadFiles = async (filesToUpload: File[]) => {
    if (!filesToUpload.length) return;
    if (!requireAuth()) return;
    setApiError(null);
    setUploadResultLabel(null);
    setUploadProgressLabel("업로드 전 개인정보 마스킹 중");
    setBusyLabel("업로드 및 분석 중");
    setActiveStep(1);
    const formData = new FormData();
    try {
      const { files, redactionCount } = await sanitizeFilesForUpload(filesToUpload);
      setUploadProgressLabel("서버 업로드 및 OCR 분석 중");
      setActiveStep(2);
      files.forEach((file, index) => {
        const originalFile = filesToUpload[index];
        formData.append("files", file);
        formData.append("documentTypes", stagedFileTypes[stagedFileKey(originalFile)] ?? AUTO_DOCUMENT_TYPE);
      });
      formData.append("redactionCount", String(redactionCount));
      formData.append("caseMemo", caseMemo.trim());
      const review = await requestJson<BackendReview>("/api/reviews", { method: "POST", body: formData });
      applyReview(review);
      setUploadProgressLabel("정합성 검증 결과 수신 중");
      let completedReview = review;
      if (!["VERIFIED", "REPORT_READY"].includes(review.stage)) {
        completedReview = await pollReview(review.id, (nextReview) => ["VERIFIED", "REPORT_READY"].includes(nextReview.stage));
      }
      setUploadResultLabel(`${completedReview.documents.length}개 문서 분석 완료 · 검증 ${completedReview.rules.length}건 · PII ${completedReview.piiRedactionCount}건`);
      setStagedFiles([]);
      setStagedFileTypes({});
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "파일 업로드 분석 요청에 실패했습니다.");
      setUploadResultLabel(null);
      setActiveStep(0);
    } finally {
      setBusyLabel(null);
      setUploadProgressLabel(null);
      if (fileInputRef.current) fileInputRef.current.value = "";
    }
  };

  const startSelectedFileReview = () => {
    if (stagedFiles.length) {
      void uploadFiles(stagedFiles);
      return;
    }
    setApiError("검토할 PDF 또는 이미지 파일을 먼저 선택해 주세요.");
    fileInputRef.current?.click();
  };

  const generateReport = async () => {
    if (!requireAuth()) return;
    if (!reviewId) {
      setApiError("먼저 문서를 업로드하고 검증을 완료해 주세요.");
      setActiveView("new");
      return;
    }
    setApiError(null);
    setActiveView("report");
    setActiveStep(5);
    setReportStatus("generating");
    setBusyLabel("보고서 생성 중");
    try {
      const review = await requestJson<BackendReview>(`/api/reviews/${reviewId}/reports`, { method: "POST" });
      applyReview(review);
      if (review.reportStatus !== "done") {
        await pollReview(review.id, (nextReview) => nextReview.reportStatus === "done" || nextReview.stage === "REPORT_READY");
      }
      setActiveStep(5);
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "보고서 생성 요청에 실패했습니다.");
      setReportStatus("ready");
    } finally {
      setBusyLabel(null);
    }
  };

  const relabelDocument = async (document: ReviewDocument, label: string) => {
    if (!requireAuth()) return;
    if (!reviewId || !document.id) {
      setDocuments((current) => current.map((item) => (item.fileName === document.fileName ? { ...item, label, status: "확인 필요", severity: "yellow" } : item)));
      return;
    }
    try {
      const review = await requestJson<BackendReview>(`/api/reviews/${reviewId}/documents/${document.id}/classification`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ label }),
      });
      applyReview(review);
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "문서 유형 변경에 실패했습니다.");
    }
  };

  const updateChecklist = async (item: ChecklistItem, checked: boolean) => {
    if (!requireAuth()) return;
    setChecklist((current) => ({ ...current, [item.id]: checked }));
    if (!reviewId) return;
    try {
      const review = await requestJson<BackendReview>(`/api/reviews/${reviewId}/checklist/${item.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ checked }),
      });
      applyReview(review);
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "체크리스트 저장에 실패했습니다.");
    }
  };

  const updateSelectedField = async () => {
    if (!requireAuth()) return;
    if (!selectedDocument || !selectedField) {
      setApiError("수정할 OCR 추출 필드를 먼저 선택해 주세요.");
      return;
    }
    const nextValue = window.prompt("수정할 추출값을 입력하세요.", selectedField?.value ?? "");
    if (nextValue == null || !selectedField) return;
    if (!reviewId || !selectedDocument.id || !selectedField.id) {
      const nextDocuments = documents.map((document) =>
        document.fileName === selectedDocument.fileName
          ? {
              ...document,
              fields: document.fields.map((item, index) => (index === selectedFieldIndex ? { ...item, value: nextValue, normalizedValue: nextValue, confidence: 100, severity: "green" as Severity } : item)),
            }
          : document,
      );
      setDocuments(nextDocuments);
      setSelectedDocument(nextDocuments.find((document) => document.fileName === selectedDocument.fileName) ?? selectedDocument);
      return;
    }
    try {
      const review = await requestJson<BackendReview>(`/api/reviews/${reviewId}/documents/${selectedDocument.id}/fields/${selectedField.id}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ value: nextValue }),
      });
      applyReview(review);
    } catch (error) {
      setApiError(error instanceof Error ? error.message : "추출값 수정에 실패했습니다.");
    }
  };

  const downloadArtifact = async (artifactId: string, fileName: string, label: string) => {
    if (!requireAuth()) return;
    if (reviewId && artifacts.some((artifact) => artifact.id === artifactId)) {
      try {
        const response = await fetch(apiUrl(`/api/reviews/${reviewId}/artifacts/${artifactId}`));
        if (!response.ok) {
          const error = (await response.json().catch(() => null)) as { message?: string } | null;
          throw new Error(error?.message ?? "파일 다운로드에 실패했습니다.");
        }
        saveBlob(await response.blob(), fileName);
      } catch (error) {
        setApiError(error instanceof Error ? error.message : "파일 다운로드에 실패했습니다.");
      }
      return;
    }
    const content = [
      "여신 사전 검토 자동 보고서 SaaS",
      label,
      "본 문서는 AI 자동 생성 초안이며 담당자의 최종 확인이 필수적으로 수반되어야 합니다.",
      `검토 대상: ${caseInfo.companyName}`,
      `신호등 요약: 위험 ${counts.red}건, 주의 ${counts.yellow}건, 정상 ${counts.green}건`,
      `담당자 체크리스트: ${checklistDone}/${checklistItems.length} 완료`,
    ].join("\n");
    const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
    saveBlob(blob, fileName);
  };

  return (
    <div className={`appShell ${activeView === "home" ? "landingShell" : ""}`}>
      <aside className="sidebar" hidden={activeView === "home"}>
        <div className="brand">
          <div className="brandMark">
            <Banknote size={22} />
          </div>
          <div>
            <strong>Modaly</strong>
            <span>Credit Review</span>
          </div>
        </div>

        <nav className="navList" aria-label="주요 메뉴">
          <button className={`navItem ${activeView === "home" ? "active" : ""}`} type="button" onClick={() => openView("home")}>
            <LayoutDashboard size={18} />
            홈
          </button>
          <button className={`navItem ${activeView === "new" ? "active" : ""}`} type="button" onClick={() => openView("new", 0)}>
            <CloudUpload size={18} />
            새 검토
          </button>
          <button className={`navItem ${activeView === "cases" ? "active" : ""}`} type="button" onClick={() => openView("cases")}>
            <Files size={18} />
            검토함
          </button>
          <button className={`navItem ${activeView === "ocr" ? "active" : ""}`} type="button" onClick={() => openView("ocr", 2)}>
            <FileSearch size={18} />
            OCR 검증
          </button>
          <button className={`navItem ${activeView === "rules" ? "active" : ""}`} type="button" onClick={() => openView("rules", 4)}>
            <ShieldCheck size={18} />
            룰 검증
          </button>
          <button className={`navItem ${activeView === "checklist" ? "active" : ""}`} type="button" onClick={() => openView("checklist", 4)}>
            <ClipboardCheck size={18} />
            체크리스트
          </button>
          <button className={`navItem ${activeView === "report" ? "active" : ""}`} type="button" onClick={() => openView("report", 5)}>
            <FileSpreadsheet size={18} />
            보고서
          </button>
          <button className={`navItem ${activeView === "audit" ? "active" : ""}`} type="button" onClick={() => openView("audit")}>
            <History size={18} />
            감사 로그
          </button>
          <button className={`navItem ${activeView === "api" ? "active" : ""}`} type="button" onClick={() => openView("api")}>
            <KeyRound size={18} />
            API/웹훅
          </button>
          <button className={`navItem ${activeView === "organization" ? "active" : ""}`} type="button" onClick={() => openView("organization")}>
            <Building2 size={18} />
            조직 설정
          </button>
          <button className={`navItem ${activeView === "admin" ? "active" : ""}`} type="button" onClick={() => openView("admin")}>
            <Settings size={18} />
            관리자
          </button>
        </nav>

        <div className="sidebarFooter">
          <div className="securityBox">
            <LockKeyhole size={17} />
            <div>
              <strong>PII 마스킹 활성</strong>
              <span>브라우저단 원본 개인정보 전송 최소화</span>
            </div>
          </div>
          <button className={`settingsButton ${activeView === "organization" ? "active" : ""}`} type="button" onClick={() => openView("organization")}>
            <Settings size={17} />
            SaaS 정책
          </button>
        </div>
      </aside>

      <main className={`main ${activeView === "home" ? "homeMain" : ""}`}>
        <section className="landingHome" hidden={activeView !== "home"}>
          <header className="landingNav">
            <div className="landingBrand">
              <div className="brandMark">
                <Banknote size={22} />
              </div>
              <div>
                <strong>Modaly</strong>
                <span>Credit Review SaaS</span>
              </div>
            </div>
            <div className="landingNavActions">
              <button className="secondaryButton" type="button" onClick={() => openView("cases")}>
                <Files size={17} />
                검토함
              </button>
              <button className="primaryButton" type="button" onClick={enterWorkspace}>
                <CloudUpload size={17} />
                새 작업 시작
              </button>
            </div>
          </header>

          <section className="landingHero" aria-label="홈 메인">
            <span className="heroBadge landingBadge">
              <Sparkles size={16} />
              금융 문서 검토 자동화 SaaS
            </span>
            <h1>여신 서류 검토를<br />하나의 작업 캔버스에서</h1>
            <p>
              PDF와 이미지를 업로드하면 OCR 판독, OpenAI 구조화, Java 룰 엔진 검증,
              담당자 확인, 보고서 초안 생성까지 한 흐름으로 정리합니다.
            </p>

            <div className="landingComposer" role="group" aria-label="새 작업 입력">
              <div className="landingComposerHeader">
                <span>검토 목적을 입력하고 작업을 시작하세요</span>
                <button className="secondaryButton" type="button" onClick={() => setCaseMemo("운전자금 대출 사전검토. 사업자번호, 대표자명, 납세증명서 유효기간, 체납 여부를 우선 확인")}>
                  <Sparkles size={16} />
                  예시 입력
                </button>
              </div>
              <textarea
                value={caseMemo}
                onChange={(event) => setCaseMemo(event.target.value)}
                placeholder="예: 신규 운전자금 3억, 국세/지방세 납세증명서와 최근 2개년 재무제표 기준으로 검토"
                aria-label="홈 검토 목적"
              />
              <div className="landingComposerFooter">
                <small>AI는 최종 판단자가 아니라 담당자 검토 보조 도구입니다.</small>
                <button className="primaryButton large" type="button" onClick={enterWorkspace}>
                  <ArrowRight size={18} />
                  새 작업 시작
                </button>
              </div>
            </div>

            <section
              className={`landingProductDemo heroDemo ${landingReveal.demo ? "revealed" : ""}`}
              ref={landingDemoRef}
              data-reveal="demo"
              aria-label="실제 사용 데모"
            >
              <div className="demoVideoShell" aria-label="새 검토 사용 흐름 미리보기">
              <div className="demoVideoTop">
                <div className="demoVideoDots">
                  <span />
                  <span />
                  <span />
                </div>
                <strong>Modaly 작업 캔버스</strong>
                <em>실제 검토 플로우 미리보기</em>
              </div>
              <div className="demoPlayback">
                <aside className="demoMenu">
                  <span className="active">새 검토</span>
                  <span>OCR 검증</span>
                  <span>룰 검증</span>
                  <span>체크리스트</span>
                  <span>보고서</span>
                </aside>
                <div className="demoScene">
                  <div className="demoCursor" aria-hidden="true" />
                  <div className="demoToast" aria-hidden="true">
                    검토 시작 클릭 → OCR/룰 검증 자동 실행
                  </div>
                  <article className="demoPanel upload">
                    <div className="demoPanelHeader">
                      <CloudUpload size={18} />
                      <strong>PDF/이미지 업로드</strong>
                    </div>
                    <div className="demoUploadBox">
                      <span>사업자등록증.pdf</span>
                      <span>지방세 납세증명서.pdf</span>
                      <span>재무제표_2025.pdf</span>
                    </div>
                    <button type="button">검토 시작</button>
                  </article>
                  <article className="demoPanel ocr">
                    <div className="demoPanelHeader">
                      <FileSearch size={18} />
                      <strong>스플릿 뷰 OCR 검증</strong>
                    </div>
                    <div className="demoSplit">
                      <div className="demoSourceDoc">
                        <div className="demoLine wide" />
                        <div className="demoBbox green" />
                        <div className="demoBbox red" />
                      </div>
                      <div className="demoFields">
                        <span>사업자번호 · 97%</span>
                        <span>유효기간 · 확인 필요</span>
                        <span>체납 여부 · 근거 있음</span>
                      </div>
                    </div>
                  </article>
                  <article className="demoPanel rules">
                    <div className="demoPanelHeader">
                      <ShieldCheck size={18} />
                      <strong>결정론적 룰 검증</strong>
                    </div>
                    <div className="demoRuleList">
                      <span className="green">사업자번호 일치</span>
                      <span className="yellow">유효기간 담당자 확인</span>
                      <span className="red">필수서류 누락</span>
                    </div>
                  </article>
                  <article className="demoPanel report">
                    <div className="demoPanelHeader">
                      <FileSpreadsheet size={18} />
                      <strong>보고서 초안 생성</strong>
                    </div>
                    <div className="demoReportPaper">
                      <span />
                      <span />
                      <span />
                    </div>
                    <small>담당자 승인 후 다운로드 허용</small>
                  </article>
                </div>
              </div>
              <div className="demoProgress">
                <span />
              </div>
              <div className="demoTimeline" aria-hidden="true">
                <span>파일 선택</span>
                <span>OCR 추출</span>
                <span>룰 검증</span>
                <span>보고서 초안</span>
              </div>
              </div>
            </section>
          </section>

          <section
            className={`landingDifferentiators ${landingReveal.diff ? "revealed" : ""}`}
            ref={landingDiffRef}
            data-reveal="diff"
            aria-label="Modaly 차별화"
          >
            <div className="diffIntro">
              <span className="eyebrow">왜 Modaly인가</span>
              <h2>기존 금융 AI SaaS와 다른 검토 구조</h2>
              <p>문서를 요약하는 AI가 아니라, 원문 근거와 결정론적 룰을 중심으로 담당자가 검토할 수 있는 업무 시스템입니다.</p>
            </div>
            <div className="diffStatement">
              <strong>AI가 그럴듯하게 판단하는 화면이 아니라, 담당자가 근거를 확인하고 승인할 수 있는 금융 문서 검토 콘솔입니다.</strong>
              <div>
                <span>OCR 원문 좌표</span>
                <span>코드 기반 룰 판정</span>
                <span>승인/감사 로그</span>
              </div>
            </div>
            <div className="diffCardGrid">
              {differentiatorCards.map((card, index) => {
                const Icon = card.icon;
                return (
                  <article className="diffCard" style={{ ["--card-index" as string]: index }} key={card.title}>
                    <div className="diffIcon">
                      <Icon size={22} />
                    </div>
                    <strong>{card.title}</strong>
                    <div className="diffCompare">
                      <span>기존 방식</span>
                      <p>{card.before}</p>
                    </div>
                    <div className="diffCompare modaly">
                      <span>Modaly 방식</span>
                      <p>{card.after}</p>
                    </div>
                  </article>
                );
              })}
            </div>
          </section>

          <section
            className={`landingSequence ${landingReveal.sequence ? "revealed" : ""}`}
            ref={landingSequenceRef}
            data-reveal="sequence"
            aria-label="단계별 사용 방법"
          >
            <div className="sequenceIntro">
              <span className="eyebrow">사용 방법</span>
              <h2>단계별 작업이 순서대로 진행됩니다</h2>
            </div>
            <div className="sequenceTrack">
              {[
                { icon: CloudUpload, title: "파일 업로드", detail: "PDF 또는 이미지를 선택하고 문서 유형을 직접 지정하거나 AI 자동 판별을 사용합니다." },
                { icon: FileSearch, title: "OCR 판독", detail: "Upstage OCR이 원문 텍스트, 표, bbox 좌표, confidence를 추출합니다." },
                { icon: ShieldCheck, title: "검증", detail: "OpenAI는 구조화만 돕고, 최종 판단은 Java 룰 엔진이 결정론적으로 수행합니다." },
                { icon: ClipboardCheck, title: "담당자 확인", detail: "빨강/노랑 항목을 담당자가 확인하고 필드 수정 이력과 감사 로그를 남깁니다." },
                { icon: FileSpreadsheet, title: "보고서 생성", detail: "승인 후 Word, Excel, PDF 보고서 초안을 생성하고 다운로드/API 전송을 허용합니다." },
              ].map((step, index) => {
                const Icon = step.icon;
                return (
                  <article className="sequenceStep" style={{ ["--step-index" as string]: index }} key={step.title}>
                    <div className="sequenceNumber">0{index + 1}</div>
                    <div className="sequenceIcon">
                      <Icon size={22} />
                    </div>
                    <strong>{step.title}</strong>
                    <p>{step.detail}</p>
                  </article>
                );
              })}
            </div>
          </section>
        </section>

        <header className="topbar" hidden={activeView === "home"}>
          <div>
            <span className="eyebrow">금융 서류 검토 자동화 SaaS</span>
            <h1>여신 사전 검토 자동 보고서</h1>
          </div>
          <div className="topbarActions">
            {isAuthenticated && authUser ? (
              <div className="authPill">
                <KeyRound size={16} />
                <span>{authUser.email}</span>
                <strong>{authUser.plan}</strong>
                <button type="button" onClick={logout}>
                  로그아웃
                </button>
              </div>
            ) : (
              <form className="authForm" onSubmit={login}>
                <input
                  aria-label="로그인 이메일"
                  value={authEmail}
                  onChange={(event) => setAuthEmail(event.target.value)}
                  placeholder="admin@modaly.local"
                />
                <input
                  aria-label="로그인 비밀번호"
                  value={authPassword}
                  onChange={(event) => setAuthPassword(event.target.value)}
                  placeholder="비밀번호"
                  type="password"
                />
                <button className="secondaryButton" type="submit" disabled={authBusy}>
                  <LogIn size={16} />
                  {authBusy ? "확인 중" : "로그인"}
                </button>
              </form>
            )}
            <label className="searchBox">
              <Search size={17} />
              <input
                aria-label="검토 건 검색"
                placeholder="기업명, 사업자번호, API 요청 ID 검색"
                value={caseSearch}
                onChange={(event) => setCaseSearch(event.target.value)}
                onFocus={() => openView("cases")}
              />
            </label>
            <button className="iconButton" type="button" aria-label="알림">
              <Bell size={19} />
            </button>
            <button className="primaryButton" type="button" onClick={enterWorkspace}>
              <CloudUpload size={18} />
              새 검토 시작
            </button>
          </div>
        </header>

        <section className="assistiveNotice" aria-label="AI 보조 도구 안내" hidden={activeView === "home"}>
          <ShieldCheck size={20} />
          <div>
            <strong>AI는 담당자의 최종 여신 판단을 대체하지 않습니다.</strong>
            <span>본 화면의 추출값, 검증 결과, 보고서는 담당자 검토를 보조하는 초안이며 최종 확인 후 사용해야 합니다.</span>
          </div>
        </section>

        <section className="stageRail" aria-label="현재 처리 단계" hidden={activeView === "home"}>
          {stages.map((stage, index) => (
            <button
              className={`stageItem ${stage.status}`}
              type="button"
              onClick={() => openView(viewFromStep(index), index)}
              key={stage.id}
              aria-current={stage.status === "active" ? "step" : undefined}
            >
              <span className="stageIndex">{index + 1}</span>
              <span>
                <strong>{stage.label}</strong>
                <small>{stage.status === "complete" ? "완료" : stage.status === "active" ? "현재 단계" : "대기"}</small>
              </span>
            </button>
          ))}
        </section>

        <div className={`workspace ${activeView === "checklist" ? "singlePanel" : ""}`} hidden={!showWorkspace}>
          <section className="canvas" hidden={activeView === "checklist"}>
            <div className="uploadArea" hidden={activeView !== "new"}>
              <div className="uploadHeader">
                <div>
                  <span className="eyebrow">신규 검토 건</span>
                  <h2>사업자 대출 서류 묶음을 업로드하세요</h2>
                </div>
                <span className="slaBadge">
                  <Timer size={16} />
                  P95 3분 이내
                </span>
              </div>

              <div
                className={`uploadDropzone ${isUploadProcessing ? "processing" : uploadResultLabel ? "complete" : stagedFiles.length ? "ready" : ""}`}
                onDragOver={(event) => event.preventDefault()}
                onDrop={(event) => {
                  event.preventDefault();
                  selectFiles(event.dataTransfer.files);
                }}
              >
                {isUploadProcessing ? (
                  <div className="processState" aria-live="polite">
                    <div className="processRing">
                      <span>{activeStep + 1}</span>
                    </div>
                    <div>
                      <strong>{uploadProgressLabel ?? "문서 검토를 진행하고 있습니다"}</strong>
                      <p>업로드 파일을 마스킹, OCR 추출, 필드 구조화, 정합성 검증 순서로 처리합니다.</p>
                    </div>
                    <div className="processSteps">
                      {stages.map((stage) => (
                        <span className={stage.status} key={`upload-${stage.id}`}>
                          {stage.short}
                        </span>
                      ))}
                    </div>
                  </div>
                ) : uploadResultLabel ? (
                  <div className="processState done" aria-live="polite">
                    <div className="doneMark">
                      <BadgeCheck size={34} />
                    </div>
                    <div>
                      <strong>검토가 완료되었습니다</strong>
                      <p>{uploadResultLabel}</p>
                    </div>
                    <div className="uploadActions">
                      <button className="primaryButton large" type="button" onClick={() => openView("ocr", 4)}>
                        <FileSearch size={18} />
                        결과 보기
                      </button>
                      <button className="secondaryButton large" type="button" onClick={() => fileInputRef.current?.click()}>
                        <Files size={18} />
                        다른 파일 선택
                      </button>
                    </div>
                  </div>
                ) : (
                  <>
                    <div className="uploadIcon">
                      <CloudUpload size={34} />
                    </div>
                    <div>
                      <strong>{stagedFiles.length ? `${stagedFiles.length}개 파일이 준비되었습니다` : "PDF, JPG, PNG 서류를 한 번에 업로드"}</strong>
                      <p>
                        {stagedFiles.length
                          ? "아래 검토 시작 버튼을 누르면 개인정보 마스킹 후 OCR, 검증, 보고서 준비 단계로 진행합니다."
                          : "사업자등록증, 부가세 증명, 국세·지방세 납세증명서, 임대차계약서, 재무제표 2개년을 자동 분류합니다."}
                      </p>
                    </div>
                    {stagedFiles.length > 0 && (
                      <div className="selectedFiles" aria-label="선택된 파일">
                        {stagedFiles.map((file) => (
                          <div className="selectedFileRow" key={stagedFileKey(file)}>
                            <span className="selectedFileMeta">
                              <FileCheck2 size={15} />
                              <strong>{file.name}</strong>
                              <small>{Math.max(1, Math.round(file.size / 1024))}KB</small>
                            </span>
                            <select
                              className="selectedFileType"
                              aria-label={`${file.name} 문서 유형`}
                              value={stagedFileTypes[stagedFileKey(file)] ?? AUTO_DOCUMENT_TYPE}
                              onChange={(event) => setStagedFileType(file, event.target.value)}
                            >
                              {documentTypeOptions.map((option) => (
                                <option key={option}>{option}</option>
                              ))}
                            </select>
                          </div>
                        ))}
                      </div>
                    )}
                    <div className="uploadActions">
                      <button className="primaryButton large" type="button" onClick={startSelectedFileReview} disabled={Boolean(busyLabel)}>
                        <Sparkles size={18} />
                        {stagedFiles.length ? "검토 시작" : "파일 선택 후 검토 시작"}
                      </button>
                      <button className="secondaryButton large" type="button" onClick={() => fileInputRef.current?.click()} disabled={Boolean(busyLabel)}>
                        <Files size={18} />
                        {stagedFiles.length ? "파일 다시 선택" : "파일 선택"}
                      </button>
                    </div>
                  </>
                )}
                <input
                  className="hiddenFileInput"
                  ref={fileInputRef}
                  type="file"
                  multiple
                  accept="application/pdf,image/png,image/jpeg,image/webp,image/bmp"
                  onChange={(event) => selectFiles(event.target.files)}
                />
              </div>

              <div className="policyGrid" aria-label="업로드 정책">
                <div className="policyCard">
                  <strong>지원 형식</strong>
                  <span>PDF, JPG, PNG</span>
                </div>
                <div className="policyCard">
                  <strong>최대 파일 수</strong>
                  <span>20개 / 파일당 50MB</span>
                </div>
                <div className="policyCard warning">
                  <strong>미지원 처리</strong>
                  <span>미분류/미지원 표시 후 재시도 또는 재라벨링</span>
                </div>
                <div className="policyCard">
                  <strong>운영 지표</strong>
                  <span>업로드 후 P95 3분 이내 생성</span>
                </div>
              </div>

              <div className="promptBar">
                <PanelLeft size={18} />
                <label>
                  <strong>OpenAI 검토 메모</strong>
                  <textarea
                  aria-label="검토 메모"
                  value={caseMemo}
                  onChange={(event) => setCaseMemo(event.target.value)}
                    placeholder="예: 신규 운전자금 3억, 최근 2개년 재무제표 기준으로 검토"
                  />
                </label>
                <button className="iconButton filled" type="button" aria-label="검토 메모 적용" onClick={startSelectedFileReview}>
                  <ArrowRight size={18} />
                </button>
              </div>
              {(busyLabel || apiError || reviewId) && (
                <div className={`apiStatus ${apiError ? "error" : ""}`}>
                  <Database size={16} />
                  <span>{apiError ?? busyLabel ?? `API 연결됨 · 검토 ID ${reviewId}`}</span>
                </div>
              )}
            </div>

            <section className="dashboardOverview" hidden={activeView !== "home"}>
              <section className="homeHero" aria-label="Modaly 홈">
                <div className="homeHeroCopy">
                  <span className="heroBadge">
                    <Sparkles size={16} />
                    금융 문서 검토 자동화 SaaS
                  </span>
                  <h2>대화하고 업로드하면, 여신 사전검토가 완성됩니다.</h2>
                  <p>
                    사업자등록증, 납세증명서, 임대차계약서, 재무제표를 하나의 캔버스에서 OCR 판독,
                    룰 검증, 담당자 확인, 보고서 초안 생성까지 이어갑니다.
                  </p>
                </div>

                <div className="heroComposer" role="group" aria-label="새 작업 시작">
                  <div className="composerTop">
                    <span>0/1000</span>
                    <button className="secondaryButton" type="button" onClick={() => setCaseMemo("신규 운전자금 대출 검토. 국세/지방세 유효기간과 사업자번호 정합성을 우선 확인")}>
                      <Sparkles size={16} />
                      주제 추천
                    </button>
                  </div>
                  <textarea
                    value={caseMemo}
                    onChange={(event) => setCaseMemo(event.target.value)}
                    placeholder="예: 신규 운전자금 3억, 최근 2개년 재무제표와 납세증명서 기준으로 검토"
                    aria-label="홈 검토 메모"
                  />
                  <div className="composerActions">
                    <button className="primaryButton large" type="button" onClick={() => openView("new", 0)}>
                      <CloudUpload size={18} />
                      새 작업 시작
                    </button>
                    <button className="secondaryButton large" type="button" onClick={() => openView("cases")}>
                      <Files size={18} />
                      검토함 보기
                    </button>
                  </div>
                  <small>업로드한 문서는 AI 학습에 사용되지 않으며, 최종 판단은 담당자가 수행합니다.</small>
                </div>

                <div className="heroCanvasPreview" aria-label="검토 캔버스 미리보기">
                  <div className="canvasChrome">
                    <span />
                    <span />
                    <span />
                    <strong>Credit Review Canvas</strong>
                  </div>
                  <div className="canvasBody">
                    <aside>
                      <button className="active">사업자등록증</button>
                      <button>지방세 납세증명서</button>
                      <button>재무제표</button>
                    </aside>
                    <div className="canvasDocument">
                      <div className="docLine wide" />
                      <div className="docLine" />
                      <div className="docBbox green" />
                      <div className="docBbox red" />
                      <div className="docLine short" />
                    </div>
                    <div className="canvasResult">
                      <strong>룰 검증</strong>
                      <span className="statusPill green">사업자번호 일치</span>
                      <span className="statusPill yellow">유효기간 확인</span>
                      <span className="statusPill red">필수 서류 누락</span>
                    </div>
                  </div>
                </div>
              </section>

              <section className="homeHowTo" aria-label="사용 방법">
                <div className="sectionHeader">
                  <div>
                    <span className="eyebrow">사용 방법</span>
                    <h2>아래로 내려가며 검토 흐름을 확인하세요</h2>
                  </div>
                </div>
                <div className="howToTimeline">
                  {[
                    { icon: CloudUpload, title: "파일 업로드", detail: "PDF와 이미지만 받습니다. 브라우저에서 PII를 먼저 마스킹하고 서버로 전송합니다." },
                    { icon: FileSearch, title: "OCR 판독", detail: "Upstage OCR이 문서 유형, 원문 텍스트, bbox, confidence를 추출합니다." },
                    { icon: ShieldCheck, title: "룰 검증", detail: "OpenAI는 구조화만 돕고, 사업자번호·유효기간·체납·재무 룰은 Java 코드가 판단합니다." },
                    { icon: FileSpreadsheet, title: "보고서 초안", detail: "담당자 확인 후 Word, Excel, PDF 보고서 초안을 생성하고 감사 로그를 남깁니다." },
                  ].map((step, index) => {
                    const Icon = step.icon;
                    return (
                      <article className="howToStep" style={{ ["--step-index" as string]: index }} key={step.title}>
                        <div className="howToIcon">
                          <Icon size={21} />
                        </div>
                        <span>0{index + 1}</span>
                        <strong>{step.title}</strong>
                        <p>{step.detail}</p>
                      </article>
                    );
                  })}
                </div>
              </section>

              <div className="sectionHeader">
                <div>
                  <span className="eyebrow">운영 현황</span>
                  <h2>업로드 이후 처리 상태를 한눈에 확인합니다</h2>
                </div>
                <button className="primaryButton" type="button" onClick={() => openView("new", 0)}>
                  <CloudUpload size={17} />
                  새 작업 시작
                </button>
              </div>

              <div className="dashboardStats">
                {dashboardCards.map((card) => {
                  const Icon = card.icon;
                  return (
                    <article className={`dashboardStat ${card.tone}`} key={card.label}>
                      <Icon size={19} />
                      <span>{card.label}</span>
                      <strong>{card.value}</strong>
                      <small>{card.detail}</small>
                    </article>
                  );
                })}
              </div>

              <div className="operationsConsole">
                <article className="operationsPanel">
                  <div className="panelTitle">
                    <Database size={18} />
                    <strong>Public SaaS 운영 지표</strong>
                  </div>
                  <div className="opsMetricGrid">
                    <span>
                      <small>OCR 실패율</small>
                      <strong>{operationalStats.ocrFailureRate}%</strong>
                    </span>
                    <span>
                      <small>API 호출</small>
                      <strong>{usageSummary?.apiCalls ?? 0}</strong>
                    </span>
                    <span>
                      <small>보고서 생성</small>
                      <strong>{usageSummary?.reportGenerations ?? 0}</strong>
                    </span>
                    <span>
                      <small>다운로드</small>
                      <strong>{usageSummary?.downloadCount ?? 0}</strong>
                    </span>
                  </div>
                </article>
                <article className="operationsPanel">
                  <div className="panelTitle">
                    <Files size={18} />
                    <strong>최근 검토 패키지</strong>
                  </div>
                  <div className="caseMiniList">
                    {(operationsOverview?.recentCases.length ? operationsOverview.recentCases : filteredReviewCases).slice(0, 4).map((item) => (
                      <button className={`caseMiniItem ${item.severity}`} type="button" key={item.id} onClick={() => openReviewCase(item.id)}>
                        <strong>{item.companyName}</strong>
                        <span>{item.stage} · {item.approvalStatus} · {item.overallScore}%</span>
                      </button>
                    ))}
                    {!reviewCases.length && (
                      <div className="emptyState compact">
                        <Files size={24} />
                        <strong>검토 패키지가 없습니다</strong>
                        <span>새 검토에서 서류 패키지를 업로드하면 여기에 표시됩니다.</span>
                      </div>
                    )}
                  </div>
                </article>
              </div>

              <div className="dashboardGrid">
                <article className="dashboardPanel">
                  <div className="panelTitle">
                    <Files size={18} />
                    <strong>서류 패키지 완성도</strong>
                  </div>
                  <div className="readinessBar" aria-label={`서류 패키지 완성도 ${packageReadiness}%`}>
                    <span style={{ width: `${packageReadiness}%` }} />
                  </div>
                  <div className="documentReadinessList">
                    {requiredDocumentStatus.map((item) => (
                      <button
                        className={`readinessRow ${item.document ? item.severity : "missing"}`}
                        type="button"
                        onClick={() => {
                          if (item.document) {
                            setSelectedDocument(item.document);
                            setSelectedFieldIndex(0);
                            openView("ocr", 2);
                          } else {
                            openView("new", 0);
                          }
                        }}
                        key={item.type}
                      >
                        <span className={`severityDot ${item.document ? item.severity : "yellow"}`} />
                        <strong>{item.type}</strong>
                        <em>{item.document ? item.status : "미제출"}</em>
                      </button>
                    ))}
                  </div>
                </article>

                <article className="dashboardPanel">
                  <div className="panelTitle">
                    <TriangleAlert size={18} />
                    <strong>우선 조치 큐</strong>
                  </div>
                  <div className="actionQueue">
                    {actionItems.length ? (
                      actionItems.map((item) => (
                        <button
                          className={`actionItem ${item.severity}`}
                          type="button"
                          onClick={() => (item.id.startsWith("missing-") ? openView("new", 0) : openView("ocr", 4))}
                          key={item.id}
                        >
                          <span className="issueTitle">
                            {item.severity === "red" ? <TriangleAlert size={16} /> : <AlertTriangle size={16} />}
                            {item.title}
                          </span>
                          <small>{item.detail}</small>
                          <em>{item.action}</em>
                        </button>
                      ))
                    ) : (
                      <div className="emptyState compact">
                        <CheckCircle2 size={24} />
                        <strong>우선 조치 항목이 없습니다</strong>
                        <span>필수 서류를 업로드하면 룰 엔진 결과가 여기에 정리됩니다.</span>
                      </div>
                    )}
                  </div>
                </article>
              </div>

              <div className="dashboardGrid secondary">
                <article className="dashboardPanel">
                  <div className="panelTitle">
                    <ShieldCheck size={18} />
                    <strong>실무 검증 준비도</strong>
                  </div>
                  <div className="qualityChecklist">
                    {displayedConfidenceItems.length ? (
                      displayedConfidenceItems.slice(0, 4).map((item) => (
                        <div className="qualityRow" key={item.label}>
                          <span>{item.label}</span>
                          <strong>{documents.length ? `${item.value}%` : "-"}</strong>
                        </div>
                      ))
                    ) : (
                      <div className="qualityRow">
                        <span>백엔드 품질 점수</span>
                        <strong>{qualityPending ? "산출 중" : "-"}</strong>
                      </div>
                    )}
                  </div>
                </article>

                <article className="dashboardPanel">
                  <div className="panelTitle">
                    <History size={18} />
                    <strong>최근 처리 이력</strong>
                  </div>
                  <div className="compactAuditList">
                    {auditEvents.length ? (
                      auditEvents.slice(-4).map((event) => (
                        <div className="compactAuditItem" key={event.id ?? `${event.time}-${event.event}`}>
                          <strong>{event.event}</strong>
                          <span>{event.actor}</span>
                          <small>{event.detail}</small>
                        </div>
                      ))
                    ) : (
                      <div className="emptyState compact">
                        <History size={24} />
                        <strong>처리 이력이 없습니다</strong>
                        <span>업로드 후 감사 로그가 자동으로 쌓입니다.</span>
                      </div>
                    )}
                  </div>
                </article>
              </div>
            </section>

            <section className="documentGrid" aria-label="업로드된 파일 및 분류 결과" hidden={activeView !== "ocr"}>
              <div className="sectionHeader">
                <div>
                  <span className="eyebrow">문서 분류 결과</span>
                  <h2>6종 서류 + 미분류/미지원 처리</h2>
                </div>
                <button className="secondaryButton" type="button" onClick={() => openView("ocr", 4)}>
                  <FileCog size={17} />
                  분류 확인 완료
                </button>
              </div>

              {documents.length > 0 && (
                <div className="confidencePanel" aria-label="검토 신뢰도 산식">
                  <div className={`confidenceHero ${visibleBackendQuality ? confidenceTone(visibleBackendQuality.overallScore) : "yellow"}`}>
                    <span className="eyebrow">종합 신뢰도</span>
                    <strong>{visibleBackendQuality ? `${visibleBackendQuality.overallScore}%` : "산출 중"}</strong>
                    <p>
                      {visibleBackendQuality
                        ? "백엔드 공식 산식 OCR 40% + Rule 60% 기준입니다. AI는 최종 판단자가 아니라 담당자 검토 보조 도구입니다."
                        : "백엔드 quality API가 OCR 40% + Rule 60% 공식 점수를 산출하는 중입니다."}
                    </p>
                    {visibleBackendQuality && (
                      <div className="qualityModeChips">
                        <span className={`statusPill ${visibleBackendQuality.severity}`}>{qualityModeLabel(visibleBackendQuality.mode)}</span>
                        <span className={visibleBackendQuality.missingDocuments?.length ? "qualityChip warn" : "qualityChip ok"}>
                          {visibleBackendQuality.missingDocuments?.length ? `누락 ${visibleBackendQuality.missingDocuments.length}` : "필수서류 충족"}
                        </span>
                        <span className={visibleBackendQuality.blockingRules?.length ? "qualityChip warn" : "qualityChip ok"}>
                          {visibleBackendQuality.blockingRules?.length ? `RED ${visibleBackendQuality.blockingRules.length}` : "차단 룰 없음"}
                        </span>
                      </div>
                    )}
                  </div>
                  <div className="confidenceMetrics">
                    {displayedConfidenceItems.length ? (
                      displayedConfidenceItems.map((item) => (
                        <div className={`confidenceMetric ${confidenceTone(item.value)}`} key={item.label}>
                          <span>{item.label}</span>
                          <strong>{item.value}%</strong>
                          <small>가중치 {item.weight}</small>
                        </div>
                      ))
                    ) : (
                      <div className="confidenceMetric yellow">
                        <span>백엔드 품질 점수</span>
                        <strong>산출 중</strong>
                        <small>OCR 40% + Rule 60%</small>
                      </div>
                    )}
                  </div>
                </div>
              )}

              {documents.length > 0 && confidenceBreakdown.reasons.length > 0 && (
                <div className="confidenceReasons">
                  {confidenceBreakdown.reasons.map((reason) => (
                    <span key={reason}>
                      <AlertTriangle size={15} />
                      {reason}
                    </span>
                  ))}
                </div>
              )}

              {documents.length ? (
                <>
                  <div className="classificationTable" role="table" aria-label="문서 분류 테이블">
                    <div className="classRow classHead" role="row">
                      <span>파일명</span>
                      <span>문서 유형</span>
                      <span>분류 신뢰도</span>
                      <span>처리 상태</span>
                      <span>작업</span>
                    </div>
                    {documents.map((document) => (
                      <div className={`classRow ${document.severity}`} role="row" key={document.id ?? document.fileName}>
                        <span>{document.fileName}</span>
                        <span>{document.label}</span>
                        <span>{document.confidence}%</span>
                        <span>{document.status}</span>
                        <select
                          className="relabelSelect"
                          aria-label={`${document.fileName} 문서 유형 재지정`}
                          value={document.label}
                          onChange={(event) => relabelDocument(document, event.target.value)}
                        >
                          {documentTypeOptions.filter((option) => option !== AUTO_DOCUMENT_TYPE).map((option) => (
                            <option key={option}>{option}</option>
                          ))}
                        </select>
                      </div>
                    ))}
                  </div>

                  <div className="docCards">
                    {documents.map((document) => (
                      <button
                        className={`docCard ${selectedDocument?.id === document.id || selectedDocument?.fileName === document.fileName ? "selected" : ""}`}
                        type="button"
                        onClick={() => {
                          setSelectedDocument(document);
                          setSelectedFieldIndex(0);
                        }}
                        key={document.id ?? document.fileName}
                      >
                        <span className={`severityDot ${document.severity}`} />
                        <strong>{document.type}</strong>
                        <small>{document.fileName}</small>
                        <span>{document.status}</span>
                      </button>
                    ))}
                  </div>
                </>
              ) : (
                <div className="emptyState">
                  <FileSearch size={30} />
                  <strong>분류된 검토 문서가 없습니다</strong>
                  <span>PDF 또는 이미지 파일을 업로드하면 Upstage OCR 판독과 OpenAI 구조화 결과가 여기에 표시됩니다.</span>
                  <button className="secondaryButton" type="button" onClick={() => openView("new", 0)}>
                    <CloudUpload size={17} />
                    새 검토로 이동
                  </button>
                </div>
              )}
            </section>

            <section className="reviewCanvas" hidden={activeView !== "ocr"}>
              <div className="sectionHeader">
                <div>
                  <span className="eyebrow">OCR 추출 및 원문 근거</span>
                  <h2>스플릿 뷰 검증</h2>
                </div>
                <div className="segmented">
                  <button className="active" type="button">
                    원문
                  </button>
                  <button type="button">필드</button>
                  <button type="button">룰</button>
                </div>
              </div>

              {selectedDocument ? (
                <div className="splitView">
                  <div className="documentPreview" aria-label="원문 문서 미리보기">
                    <div className="docToolbar">
                      <span>{selectedDocument.type}</span>
                      <span>{selectedField?.evidence ?? selectedDocument.fileName}</span>
                    </div>
                    <SourceDocumentPreview
                      document={selectedDocument}
                      selectedField={selectedField}
                      onSelectField={(field) => {
                        const nextIndex = selectedDocument.fields.findIndex((item) => (field.id ? item.id === field.id : item.label === field.label));
                        setSelectedFieldIndex(Math.max(0, nextIndex));
                      }}
                    />
                  </div>

                  <div className="fieldPanel">
                    <div className="fieldPanelHeader">
                      <div>
                        <strong>{selectedDocument.type}</strong>
                        <span>
                          선택 문서 신뢰도 {selectedDocumentConfidence.overall}% · 분류 {selectedDocumentConfidence.classification}% · 필드 {selectedDocumentConfidence.ocrFields}% · 근거 {selectedDocumentConfidence.evidence}%
                        </span>
                      </div>
                      <span className={`statusPill ${selectedDocument.severity}`}>
                        {severityLabel(selectedDocument.severity)}
                      </span>
                    </div>

                    <div className="fieldList">
                      {selectedDocument.fields.map((field, index) => (
                        <button
                          className={`fieldRow ${selectedFieldIndex === index ? "selected" : ""} ${field.needsHumanReview || !hasUsableBbox(field) ? "reviewNeeded" : ""}`}
                          type="button"
                          onClick={() => setSelectedFieldIndex(index)}
                          key={`${selectedDocument.id ?? selectedDocument.fileName}-${field.id ?? field.label}`}
                        >
                          <span>
                            <small>
                              {field.label} · 필드 신뢰도 {adjustedFieldScore(field)}% · {bboxStatusLabel(field)}
                            </small>
                            <strong>{field.value}</strong>
                            {field.normalizedValue && field.normalizedValue !== field.value ? <small>정규화 {field.normalizedValue}</small> : null}
                          </span>
                          <em className={hasUsableBbox(field) ? "bboxStatus ok" : "bboxStatus none"}>{field.evidence}</em>
                        </button>
                      ))}
                    </div>

                    {selectedField && (
                      <div className="fieldEvidenceBox">
                        <strong>원문 근거 상태</strong>
                        <span>
                          {bboxStatusLabel(selectedField)}
                          {selectedField.bboxSource ? ` · ${selectedField.bboxSource}` : ""}
                          {selectedField.needsHumanReview ? " · 담당자 확인 필요" : ""}
                        </span>
                        {selectedField.sourceText ? <small>원문: {selectedField.sourceText}</small> : <small>원문 텍스트 근거가 없습니다.</small>}
                      </div>
                    )}

                    <div className="editHistory">
                      <strong>추출값 수정 이력</strong>
                      {selectedField?.editedBy || selectedField?.editedAt ? (
                        <span>
                          {selectedField.label}: {selectedField.value} · {selectedField.editedBy ?? "담당자"} · {selectedField.editedAt ?? "시간 미기록"}
                        </span>
                      ) : (
                        <span>아직 담당자 수정 이력이 없습니다.</span>
                      )}
                    </div>

                    <button className="secondaryButton" type="button" onClick={updateSelectedField}>
                      <PenLine size={17} />
                      추출값 수정 및 이력 저장
                    </button>
                  </div>
                </div>
              ) : (
                <div className="emptyState tall">
                  <FileSearch size={34} />
                  <strong>원문 근거를 확인할 문서가 없습니다</strong>
                  <span>검토 문서를 업로드하면 원본 PDF/이미지와 OCR bbox 하이라이트가 함께 표시됩니다.</span>
                  <button className="primaryButton" type="button" onClick={() => openView("new", 0)}>
                    <CloudUpload size={17} />
                    새 검토 시작
                  </button>
                </div>
              )}
            </section>
          </section>

          <aside className="rightPanel">
            <section className="caseCard">
              <div className="caseHeader">
                <Building2 size={22} />
                <div>
                  <strong>{caseInfo.companyName}</strong>
                  <span>사업자번호 {caseInfo.businessNumber}</span>
                </div>
              </div>
              <dl className="caseMeta">
                <div>
                  <dt>검토 목적</dt>
                  <dd>{caseInfo.loanPurpose}</dd>
                </div>
                <div>
                  <dt>담당자</dt>
                  <dd>{caseInfo.owner}</dd>
                </div>
                <div>
                  <dt>현재 단계</dt>
                  <dd>{stageTemplates[activeStep].label}</dd>
                </div>
                <div>
                  <dt>요금제</dt>
                  <dd>{plan}</dd>
                </div>
                <div>
                  <dt>PII 마스킹</dt>
                  <dd>{piiRedactionCount}건 감지</dd>
                </div>
                <div>
                  <dt>체크리스트</dt>
                  <dd>{checklistDone}/{checklistItems.length} 완료</dd>
                </div>
              </dl>
            </section>

            <section className="signalPanel" hidden={activeView !== "home" && activeView !== "ocr" && activeView !== "checklist"}>
              <div className="sectionHeader compact">
                <div>
                  <span className="eyebrow">검증 결과</span>
                  <h2>신호등 요약</h2>
                </div>
              </div>
              <div className="signals">
                <button className="signal red" type="button" onClick={() => openView("ocr", 4)}>
                  <strong>{counts.red}</strong>
                  <span>위험</span>
                </button>
                <button className="signal yellow" type="button" onClick={() => openView("ocr", 4)}>
                  <strong>{counts.yellow}</strong>
                  <span>주의</span>
                </button>
                <button className="signal green" type="button" onClick={() => openView("ocr", 4)}>
                  <strong>{counts.green}</strong>
                  <span>정상</span>
                </button>
              </div>
            </section>

            <section className="rulePanel" hidden={activeView !== "ocr"}>
              <div className="sectionHeader compact">
                <div>
                  <span className="eyebrow">결정론적 룰 엔진</span>
                  <h2>상용 15개+ 검증 룰</h2>
                </div>
              </div>
              <div className="ruleMatrix">
                {ruleResults.length ? (
                  ruleResults.map((rule) => (
                    <button
                      className={`ruleItem ${rule.severity} ${selectedRule?.id === rule.id ? "selected" : ""}`}
                      type="button"
                      onClick={() => {
                        setSelectedRule(rule);
                        openView("ocr", 4);
                      }}
                      key={rule.id}
                    >
                      <span className="issueTitle">
                        {rule.severity === "red" ? <TriangleAlert size={16} /> : rule.severity === "yellow" ? <AlertTriangle size={16} /> : <CheckCircle2 size={16} />}
                        {rule.title}
                      </span>
                      <small>{rule.detail}</small>
                      <em>{rule.evidence}</em>
                    </button>
                  ))
                ) : (
                  <div className="emptyState compact">
                    <ShieldCheck size={24} />
                    <strong>실행된 검증 룰이 없습니다</strong>
                    <span>업로드와 OCR 구조화가 끝나면 15개 이상 상용 룰 결과가 표시됩니다.</span>
                  </div>
                )}
              </div>
            </section>

            <section className="issuePanel" hidden={activeView !== "ocr" && activeView !== "checklist"}>
              <div className="sectionHeader compact">
                <div>
                  <span className="eyebrow">오류 목록</span>
                  <h2>담당자 확인 필요</h2>
                </div>
              </div>
              <div className="issueList">
                {issueResults.length ? (
                  issueResults.map((issue) => (
                    <button
                      className={`issueItem ${issue.severity} ${selectedRule?.id === issue.id ? "selected" : ""}`}
                      type="button"
                      onClick={() => {
                        setSelectedRule(issue);
                        openView("ocr", 4);
                      }}
                      key={issue.id}
                    >
                      <span className="issueTitle">
                        {issue.severity === "red" ? <TriangleAlert size={16} /> : <AlertTriangle size={16} />}
                        {issue.title}
                      </span>
                      <small>{issue.detail}</small>
                      <em>{issue.evidence}</em>
                    </button>
                  ))
                ) : (
                  <div className="emptyState compact">
                    <CheckCircle2 size={24} />
                    <strong>확인할 오류가 없습니다</strong>
                    <span>검증 전이면 업로드 후 결과가 표시되고, 정상 항목만 있으면 보고서 생성으로 이어집니다.</span>
                  </div>
                )}
              </div>
            </section>

            <section className="checklistPanel" hidden={activeView !== "checklist"}>
              <div className="sectionHeader compact">
                <div>
                  <span className="eyebrow">Human-in-the-Loop</span>
                  <h2>담당자 체크리스트</h2>
                </div>
              </div>
              {checklistItems.length ? (
                checklistItems.map((item) => (
                  <label key={item.id}>
                    <input
                      type="checkbox"
                      checked={Boolean(checklist[item.id])}
                      onChange={(event) => updateChecklist(item, event.target.checked)}
                    />
                    {item.label}
                  </label>
                ))
              ) : (
                <div className="emptyState compact">
                  <ClipboardCheck size={24} />
                  <strong>체크리스트가 아직 없습니다</strong>
                  <span>문서 검증이 완료되면 담당자 확인 항목이 자동 생성됩니다.</span>
                </div>
              )}
            </section>

            <section className="selectedIssue" hidden={activeView !== "ocr" && activeView !== "checklist"}>
              <CircleHelp size={18} />
              <div>
                <strong>{selectedRule?.ownerAction ?? "검증 결과를 선택하면 담당자 조치가 표시됩니다."}</strong>
                <span>검증 결과와 체크리스트 완료 상태는 보고서 출력 및 감사 로그에 반영됩니다.</span>
              </div>
            </section>
          </aside>
        </div>

        <section className="casesSection" hidden={activeView !== "cases"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">검토함</span>
              <h2>실제 업무 큐처럼 케이스를 관리합니다</h2>
            </div>
            <button className="primaryButton" type="button" onClick={() => openView("new", 0)}>
              <CloudUpload size={17} />
              새 검토
            </button>
          </div>
          <div className="caseToolbar">
            <label className="searchBox wide">
              <Search size={17} />
              <input
                aria-label="검토함 검색"
                placeholder="기업명, 사업자번호, 담당자, API 요청 ID"
                value={caseSearch}
                onChange={(event) => setCaseSearch(event.target.value)}
              />
            </label>
            <button className="secondaryButton" type="button" onClick={loadOperations}>
              <Database size={17} />
              새로고침
            </button>
          </div>
          <div className="caseTable" role="table" aria-label="검토 케이스 목록">
            <div className="caseTableRow head" role="row">
              <span>기업명</span>
              <span>상태</span>
              <span>승인</span>
              <span>신뢰도</span>
              <span>담당자</span>
              <span>API 요청 ID</span>
            </div>
            {filteredReviewCases.length ? (
              filteredReviewCases.map((item) => (
                <button className={`caseTableRow ${item.severity}`} type="button" role="row" key={item.id} onClick={() => openReviewCase(item.id)}>
                  <span>
                    <strong>{item.companyName}</strong>
                    <small>{item.businessNumber}</small>
                  </span>
                  <span>{item.stage}</span>
                  <span>{item.approvalStatus}</span>
                  <span>{item.overallScore}% · 이슈 {item.issueCount}</span>
                  <span>{item.assignee || "미배정"}</span>
                  <span>{item.apiRequestId || "-"}</span>
                </button>
              ))
            ) : (
              <div className="emptyState">
                <Files size={30} />
                <strong>검색된 검토 건이 없습니다</strong>
                <span>새 검토에서 국내 여신 서류 패키지를 업로드하면 검토함에 누적됩니다.</span>
              </div>
            )}
          </div>
        </section>

        <section className="rulesSection" hidden={activeView !== "rules"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">결정론적 룰 검증</span>
              <h2>누락, 불일치, 만료, 체납, 확인 필요를 분리합니다</h2>
            </div>
            <button className="primaryButton" type="button" onClick={approveCurrentReview} disabled={!reviewId || ruleResults.length === 0}>
              <BadgeCheck size={17} />
              담당자 최종 승인
            </button>
          </div>
          <div className="ruleBoard">
            {["red", "yellow", "green"].map((severity) => (
              <article className={`ruleColumn ${severity}`} key={severity}>
                <div className="panelTitle">
                  {severity === "red" ? <TriangleAlert size={18} /> : severity === "yellow" ? <AlertTriangle size={18} /> : <CheckCircle2 size={18} />}
                  <strong>{severity === "red" ? "즉시 조치" : severity === "yellow" ? "확인 필요" : "통과"}</strong>
                </div>
                <div className="ruleColumnList">
                  {ruleResults.filter((rule) => rule.severity === severity).map((rule) => (
                    <button className={`ruleItem ${rule.severity}`} type="button" key={rule.id} onClick={() => setSelectedRule(rule)}>
                      <span className="issueTitle">{rule.title}</span>
                      <small>{rule.detail}</small>
                      <em>{rule.ownerAction}</em>
                    </button>
                  ))}
                  {!ruleResults.some((rule) => rule.severity === severity) && (
                    <span className="emptyColumn">해당 항목 없음</span>
                  )}
                </div>
              </article>
            ))}
          </div>
          <div className="selectedIssue standalone">
            <CircleHelp size={18} />
            <div>
              <strong>{selectedRule?.title ?? "룰을 선택하면 근거와 담당자 조치가 표시됩니다."}</strong>
              <span>{selectedRule ? `${selectedRule.evidence} · ${selectedRule.ownerAction}` : "OpenAI가 아니라 Java 룰 엔진이 최종 검증 상태를 산정합니다."}</span>
            </div>
          </div>
        </section>

        <section className="reportSection" hidden={activeView !== "report"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">보고서 생성 및 다운로드</span>
              <h2>여신 사전 검토 보고서 초안</h2>
            </div>
            <div className="headerActions">
              <button className="secondaryButton" type="button" onClick={approveCurrentReview} disabled={!reviewId || ruleResults.length === 0}>
                <BadgeCheck size={18} />
                담당자 확인/승인
              </button>
              <button className="primaryButton" type="button" onClick={generateReport} disabled={busyLabel === "보고서 생성 중"}>
                <FileCheck2 size={18} />
                {busyLabel === "보고서 생성 중" ? "보고서 생성 중" : "보고서 생성 시작"}
              </button>
            </div>
          </div>

          <div className="reportGrid">
            <div className="reportOptions">
              <label>
                보고서 제목
                <input value={`${caseInfo.companyName} 여신 사전 검토 보고서`} readOnly />
              </label>
              <label>
                보고서 형식
                <select defaultValue="word">
                  <option value="word">Word (.docx)</option>
                  <option value="excel">Excel (.xlsx)</option>
                  <option value="pdf">체크리스트 PDF</option>
                </select>
              </label>
              <label className="toggleRow">
                <input type="checkbox" defaultChecked disabled />
                본 문서는 AI 자동 생성 초안이며 담당자의 최종 확인이 필수적으로 수반되어야 합니다
              </label>
              <label className="toggleRow">
                <input type="checkbox" checked={ruleResults.some((rule) => rule.id === "human-approval" && rule.severity === "green")} readOnly />
                담당자 승인 완료 후 다운로드/API 전송 허용
              </label>
              <label className="toggleRow">
                <input type="checkbox" defaultChecked />
                주요 필드 원문 근거 링크 삽입
              </label>
              <label className="toggleRow">
                <input type="checkbox" defaultChecked />
                감사 로그 요약 포함
              </label>
            </div>

            <div className="reportStatus">
              <div className={`generationState ${reportStatus}`}>
                {reportStatus === "ready" && <FileSpreadsheet size={24} />}
                {reportStatus === "generating" && <Timer size={24} />}
                {reportStatus === "done" && <BadgeCheck size={24} />}
                <div>
                  <strong>
                    {reportStatus === "ready" && "생성 대기"}
                    {reportStatus === "generating" && "구조화 데이터 매핑 중"}
                    {reportStatus === "done" && "보고서 생성 완료"}
                  </strong>
                  <span>
                    {reportStatus === "done"
                      ? "Word, Excel, 체크리스트 PDF가 다운로드 목록에 준비되었습니다."
                      : "비동기 생성 요청으로 처리하며 P95 기준 3분 이내 완료를 목표로 합니다."}
                  </span>
                </div>
              </div>

              <div className="reportPreview">
                <strong>보고서 미리보기</strong>
                <div className="previewPaper">
                  <p>1. 기업 기본정보: {caseInfo.companyName} / {caseInfo.representative} / {caseInfo.businessNumber}</p>
                  <p>2. 신호등 요약: 위험 {counts.red}건, 주의 {counts.yellow}건, 정상 {counts.green}건</p>
                  <p>3. 주요 오류: {issueResults.map((issue) => issue.title).slice(0, 3).join(", ") || "없음"}</p>
                  <p>4. 원문 근거: {issueResults.map((issue) => issue.evidence).slice(0, 3).join(", ") || "검증 근거 없음"}</p>
                  <p className="disclaimer">본 문서는 AI 자동 생성 초안이며 담당자의 최종 확인이 필수적으로 수반되어야 합니다.</p>
                </div>
              </div>

              <div className="downloadList">
                {downloadItems.length ? (
                  downloadItems.map(({ id, fileName, label }) => (
                    <div className="downloadItem" key={id}>
                      <FileCheck2 size={18} />
                      <span>
                        <strong>{fileName}</strong>
                        <small>{label} · AI 자동 생성 초안, 최종 확인 필수 · 보관 30일</small>
                      </span>
                      <button className="iconButton" type="button" aria-label={`${fileName} 다운로드`} onClick={() => downloadArtifact(id, fileName, label)}>
                        <Download size={17} />
                      </button>
                    </div>
                  ))
                ) : (
                  <div className="emptyState compact">
                    <FileSpreadsheet size={24} />
                    <strong>생성된 산출물이 없습니다</strong>
                    <span>검증 완료 후 보고서 생성 시작을 누르면 Word, Excel, 체크리스트 PDF가 준비됩니다.</span>
                  </div>
                )}
              </div>
            </div>
          </div>
        </section>

        <section className="auditSection" hidden={activeView !== "audit"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">감사 로그 및 다운로드 관리</span>
              <h2>누가, 언제, 무엇을 처리했는지 추적</h2>
            </div>
            <span className="slaBadge">
              <History size={16} />
              다운로드 이력 포함
            </span>
          </div>
          <div className="auditList">
            {auditEvents.length ? (
              auditEvents.map((item) => (
                <article className="auditItem" key={item.id ?? `${item.time}-${item.event}`}>
                  <span>{item.time}</span>
                  <strong>{item.event}</strong>
                  <em>{item.actor}</em>
                  <p>{item.detail}</p>
                </article>
              ))
            ) : (
              <div className="emptyState">
                <History size={30} />
                <strong>감사 로그가 아직 없습니다</strong>
                <span>업로드, 분류 변경, 필드 수정, 보고서 생성, 다운로드 이벤트가 실제 처리 후 기록됩니다.</span>
              </div>
            )}
          </div>
        </section>

        <section className="apiSection" hidden={activeView !== "api"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">사용량 기반 API 상품</span>
              <h2>API 키, 웹훅, 사용량을 한 화면에서 관리합니다</h2>
            </div>
            <button className="primaryButton" type="button" onClick={createApiClient}>
              <KeyRound size={17} />
              API 키 생성
            </button>
          </div>
          <div className="apiGrid">
            <article className="apiPanel">
              <div className="panelTitle">
                <KeyRound size={18} />
                <strong>API 클라이언트</strong>
              </div>
              {lastCreatedApiKey && (
                <div className="apiKeyReveal">
                  <strong>새 API 키</strong>
                  <code>{lastCreatedApiKey}</code>
                  <span>보안상 지금 한 번만 표시됩니다.</span>
                </div>
              )}
              <div className="apiList">
                {apiClients.length ? apiClients.map((client) => (
                  <div className="apiListItem" key={client.id}>
                    <strong>{client.name}</strong>
                    <span>{client.keyPrefix}... · {client.status}</span>
                    <small>생성 {client.createdAt} · 최근 사용 {client.lastUsedAt ?? "없음"}</small>
                  </div>
                )) : (
                  <div className="emptyState compact">
                    <KeyRound size={24} />
                    <strong>API 키가 없습니다</strong>
                    <span>외부 시스템 연동용 키를 생성하세요.</span>
                  </div>
                )}
              </div>
            </article>
            <article className="apiPanel">
              <div className="panelTitle">
                <FileCog size={18} />
                <strong>웹훅 테스트</strong>
              </div>
              <label className="webhookInput">
                <span>Endpoint URL</span>
                <input value={webhookUrl} onChange={(event) => setWebhookUrl(event.target.value)} />
              </label>
              <button className="secondaryButton" type="button" onClick={testWebhook}>
                <ArrowRight size={17} />
                테스트 이벤트 전송
              </button>
              <div className="apiList">
                {webhookEndpoints.length ? webhookEndpoints.map((hook) => (
                  <div className="apiListItem" key={hook.id}>
                    <strong>{hook.url}</strong>
                    <span>{hook.enabled ? "활성" : "비활성"} · {hook.lastTestStatus ?? "테스트 전"}</span>
                    <small>최근 테스트 {hook.lastTestedAt ?? "없음"}</small>
                  </div>
                )) : (
                  <span className="emptyColumn">등록된 웹훅 없음</span>
                )}
              </div>
            </article>
            <article className="apiPanel usage">
              <div className="panelTitle">
                <Database size={18} />
                <strong>월 사용량</strong>
              </div>
              <div className="usageHero">
                <strong>{usageSummary ? `${usageSummary.monthlyQuota - usageSummary.remainingQuota}/${usageSummary.monthlyQuota}` : "-"}</strong>
                <span>{usageSummary?.yearMonth ?? "이번 달"} 사용량 · 초과 단가 {usageSummary?.overageUnitPriceKrw ?? 0}원</span>
              </div>
              <div className="opsMetricGrid">
                <span><small>검토</small><strong>{usageSummary?.reviewCount ?? 0}</strong></span>
                <span><small>API</small><strong>{usageSummary?.apiCalls ?? 0}</strong></span>
                <span><small>보고서</small><strong>{usageSummary?.reportGenerations ?? 0}</strong></span>
                <span><small>다운로드</small><strong>{usageSummary?.downloadCount ?? 0}</strong></span>
              </div>
            </article>
          </div>
        </section>

        <section className="adminSection" hidden={activeView !== "organization"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">조직 설정</span>
              <h2>테넌트 정책과 보존기간을 관리합니다</h2>
            </div>
          </div>
          <div className="adminGrid">
            <article className="adminCard">
              <UserPlus size={19} />
              <strong>계정 설정</strong>
              <span>로그인/회원가입, 비밀번호 변경, 권한 역할 관리</span>
            </article>
            <article className="adminCard">
              <KeyRound size={19} />
              <strong>보안/PII 설정</strong>
              <span>원본 미리보기 {tenantPolicy?.piiPreviewAllowed ? "허용" : "차단"} · 승인 전 다운로드 {tenantPolicy?.requireApprovalBeforeDownload ? "차단" : "허용"}</span>
            </article>
            <article className="adminCard">
              <FileX2 size={19} />
              <strong>보존 정책</strong>
              <span>{tenantPolicy?.retentionDays ?? 30}일 후 원본/산출물 삭제 · 안전하지 않은 원본 즉시 삭제</span>
            </article>
            <article className="adminCard">
              <ListChecks size={19} />
              <strong>웹훅 정책</strong>
              <span>웹훅 {tenantPolicy?.webhookEnabled ? "활성" : "비활성"} · secret 기반 서명 검증 준비</span>
            </article>
          </div>
        </section>

        <section className="adminSection" hidden={activeView !== "admin"}>
          <div className="sectionHeader">
            <div>
              <span className="eyebrow">관리자</span>
              <h2>룰 threshold, 템플릿, 운영 통제를 관리합니다</h2>
            </div>
          </div>
          <div className="adminGrid">
            <article className="adminCard">
              <ShieldCheck size={19} />
              <strong>룰 threshold</strong>
              <span>주소 유사도, OCR confidence, 부채비율, 발급일 기준 변경 시 불변 감사 로그 기록</span>
            </article>
            <article className="adminCard">
              <ListChecks size={19} />
              <strong>양식 템플릿 관리</strong>
              <span>기관별 Word/Excel 표준 템플릿과 셀 매핑 관리</span>
            </article>
            <article className="adminCard">
              <Database size={19} />
              <strong>운영 모니터링</strong>
              <span>OCR/OpenAI 실패율, queue depth, 비용 추적, 고객별 SLA 리포트</span>
            </article>
            <article className="adminCard">
              <FileX2 size={19} />
              <strong>미지원 문서 정책</strong>
              <span>미분류 라벨, 재업로드 메시지, 수동 재라벨링 옵션</span>
            </article>
          </div>
        </section>

        <section className="projectStrip" aria-label="현재 검토 건" hidden={activeView !== "home" || !currentProjectCards.length}>
          {currentProjectCards.map((project) => (
            <article className="projectCard" key={project.name}>
              <span className={`severityDot ${project.severity}`} />
              <strong>{project.name}</strong>
              <span>{project.status}</span>
              <small>
                {project.owner} · {project.time}
              </small>
            </article>
          ))}
        </section>
      </main>
    </div>
  );
}

export default App;
