package com.modaly.creditreview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

record RuleThreshold(String ruleId, double green, double yellow, double red, String unit) {
  RuleThreshold with(Double nextGreen, Double nextYellow, Double nextRed) {
    return new RuleThreshold(
        ruleId,
        nextGreen == null ? green : nextGreen,
        nextYellow == null ? yellow : nextYellow,
        nextRed == null ? red : nextRed,
        unit
    );
  }
}

@Service
class RuleThresholdService {
  private final Map<String, RuleThreshold> thresholds = new ConcurrentHashMap<>();
  private final RuleThresholdSettingRepository repository;

  RuleThresholdService() {
    this(null);
  }

  @Autowired
  RuleThresholdService(RuleThresholdSettingRepository repository) {
    this.repository = repository;
    registerDefaults();
    loadPersistedThresholds();
    persistMissingDefaults();
  }

  List<RuleThresholdResponse> list() {
    loadPersistedThresholds();
    return thresholds.values().stream()
        .map(this::toResponse)
        .sorted((a, b) -> a.ruleId().compareTo(b.ruleId()))
        .toList();
  }

  RuleThresholdResponse update(String ruleId, RuleThresholdUpdateRequest request) {
    RuleThreshold current = thresholds.computeIfAbsent(ruleId, id -> new RuleThreshold(id, 0, 0, 0, "custom"));
    RuleThreshold updated = current.with(request.green(), request.yellow(), request.red());
    thresholds.put(ruleId, updated);
    persist(updated);
    return toResponse(updated);
  }

  double green(String ruleId) {
    return threshold(ruleId).green();
  }

  double yellow(String ruleId) {
    return threshold(ruleId).yellow();
  }

  double red(String ruleId) {
    return threshold(ruleId).red();
  }

  private void register(RuleThreshold threshold) {
    thresholds.put(threshold.ruleId(), threshold);
  }

  private void registerDefaults() {
    register(new RuleThreshold("address", 90, 70, 0, "similarity"));
    register(new RuleThreshold("revenue", 0, -30, -30, "percent_drop"));
    register(new RuleThreshold("debt", 0, 300, 300, "percent"));
    register(new RuleThreshold("lease-expiry", 90, 3, 0, "days_or_months"));
    register(new RuleThreshold("recent-issue", 30, 60, 0, "days"));
    register(new RuleThreshold("ocr-field-confidence", 85, 70, 0, "score"));
  }

  private void loadPersistedThresholds() {
    if (repository == null) return;
    repository.findAll().forEach(setting -> thresholds.put(setting.ruleId, setting.toThreshold()));
  }

  private void persistMissingDefaults() {
    if (repository == null) return;
    thresholds.values().forEach(threshold -> {
      if (!repository.existsById(threshold.ruleId())) {
        repository.save(new RuleThresholdSetting(threshold));
      }
    });
  }

  private void persist(RuleThreshold threshold) {
    if (repository == null) return;
    RuleThresholdSetting setting = repository.findById(threshold.ruleId()).orElseGet(() -> new RuleThresholdSetting(threshold));
    setting.ruleId = threshold.ruleId();
    setting.apply(threshold);
    repository.save(setting);
  }

  private RuleThreshold threshold(String ruleId) {
    loadPersistedThresholds();
    return thresholds.getOrDefault(ruleId, new RuleThreshold(ruleId, 0, 0, 0, "custom"));
  }

  private RuleThresholdResponse toResponse(RuleThreshold threshold) {
    return new RuleThresholdResponse(threshold.ruleId(), threshold.green(), threshold.yellow(), threshold.red(), threshold.unit());
  }
}

@Service
class QualityService {
  private static final List<ExpectedDocument> EXPECTED_DOCUMENTS = List.of(
      new ExpectedDocument("business", "사업자등록증"),
      new ExpectedDocument("vat", "부가가치세 과세표준증명"),
      new ExpectedDocument("national-tax", "국세 납세증명서"),
      new ExpectedDocument("local-tax", "지방세 납세증명서"),
      new ExpectedDocument("lease", "임대차계약서"),
      new ExpectedDocument("financial", "재무제표 최근 2개년")
  );

  QualityResponse assess(ReviewCase review) {
    int ocrScore = ocrScore(review);
    String mode = review.documents.size() <= 1 ? "single_document" : "package";
    List<String> missingDocuments = missingDocuments(review);
    List<ValidationResult> scoredRules = scoredRules(review.validations, "single_document".equals(mode));
    int ruleScore = ruleScore(scoredRules);
    int overallScore = clamp(Math.round((float) (ocrScore * 0.4 + ruleScore * 0.6)));
    String severity = severity(overallScore);
    List<String> blockingRules = review.validations.stream()
        .filter(rule -> rule.severity == Severity.red)
        .map(rule -> rule.ruleId)
        .toList();
    return new QualityResponse(
        ocrScore,
        ruleScore,
        overallScore,
        severity,
        mode,
        missingDocuments,
        blockingRules,
        List.of(
            new QualityMetricResponse("OCR weighted score", ocrScore, severity(ocrScore), "Core field confidence weighted average"),
            new QualityMetricResponse("Rule score", ruleScore, severity(ruleScore), "GREEN=100, YELLOW=60, RED=0 deterministic rule average" + ("single_document".equals(mode) ? ", package-missing rules excluded" : "")),
            new QualityMetricResponse("Final confidence", overallScore, severity, "OCR 40% + Rule 60%")
        )
    );
  }

  private int ocrScore(ReviewCase review) {
    List<ExtractedField> fields = review.documents.stream().flatMap(document -> document.fields.stream()).toList();
    if (fields.isEmpty()) return 0;
    double totalWeight = 0;
    double weighted = 0;
    for (ExtractedField field : fields) {
      double weight = coreFieldWeight(field.label);
      totalWeight += weight;
      weighted += clamp(field.confidence) * weight;
    }
    return totalWeight == 0 ? 0 : clamp(Math.round((float) (weighted / totalWeight)));
  }

  private double coreFieldWeight(String label) {
    String key = label == null ? "" : label.toLowerCase(Locale.ROOT);
    if (key.contains("business") || key.contains("number") || key.contains("사업자") || key.contains("번호")) return 2.0;
    if (key.contains("representative") || key.contains("name") || key.contains("대표") || key.contains("납세자") || key.contains("성명")) return 1.8;
    if (key.contains("address") || key.contains("premises") || key.contains("주소") || key.contains("소재")) return 1.6;
    if (key.contains("date") || key.contains("expiry") || key.contains("valid") || key.contains("발급") || key.contains("유효") || key.contains("일자")) return 1.6;
    if (key.contains("revenue") || key.contains("sales") || key.contains("debt") || key.contains("equity") || key.contains("매출") || key.contains("부채") || key.contains("자본")) return 1.5;
    return 1.0;
  }

  private int ruleScore(List<ValidationResult> rules) {
    if (rules.isEmpty()) return 0;
    double average = rules.stream().mapToInt(rule -> switch (rule.severity) {
      case green -> 100;
      case yellow -> 60;
      case red -> 0;
    }).average().orElse(0);
    return clamp(Math.round((float) average));
  }

  private List<ValidationResult> scoredRules(List<ValidationResult> rules, boolean singleDocumentMode) {
    List<ValidationResult> base = rules.stream().filter(rule -> !isWorkflowOnlyRule(rule)).toList();
    if (!singleDocumentMode) return base;
    List<ValidationResult> filtered = base.stream().filter(rule -> !isPackageMissingRule(rule)).toList();
    return filtered.isEmpty() ? rules : filtered;
  }

  private boolean isWorkflowOnlyRule(ValidationResult rule) {
    return rule != null && "human-approval".equals(rule.ruleId);
  }

  private boolean isPackageMissingRule(ValidationResult rule) {
    if (rule == null || rule.severity != Severity.yellow) return false;
    String text = String.join(" ",
        safe(rule.title),
        safe(rule.detail),
        safe(rule.evidence),
        safe(rule.ownerAction)
    ).toLowerCase(Locale.ROOT);
    return text.contains("자료 부족")
        || text.contains("부족")
        || text.contains("누락")
        || text.contains("missing")
        || text.contains("could not be extracted")
        || text.contains("evidence missing")
        || text.contains("no issue date was found");
  }

  private List<String> missingDocuments(ReviewCase review) {
    List<String> present = review.documents.stream().map(this::canonicalDocumentType).filter(value -> !value.isBlank()).toList();
    return EXPECTED_DOCUMENTS.stream()
        .filter(expected -> !present.contains(expected.type()))
        .map(ExpectedDocument::label)
        .toList();
  }

  private String canonicalDocumentType(DocumentFile document) {
    if (document == null) return "";
    String value = String.join(" ",
        safe(document.documentType),
        safe(document.label),
        safe(document.fileName)
    ).toLowerCase(Locale.ROOT);
    if (value.contains("business_registration") || value.contains("business-registration") || value.contains("business registration") || value.contains("business license") || value.contains("사업자")) return "business";
    if (value.contains("vat") || value.contains("value added") || value.contains("부가")) return "vat";
    if (value.contains("national_tax") || value.contains("national-tax") || value.contains("national tax") || value.contains("국세")) return "national-tax";
    if (value.contains("local_tax") || value.contains("local-tax") || value.contains("local tax") || value.contains("지방세")) return "local-tax";
    if (value.contains("lease_contract") || value.contains("lease-contract") || value.contains("lease") || value.contains("rent") || value.contains("임대")) return "lease";
    if (value.contains("financial_statement") || value.contains("financial-statement") || value.contains("financial statement") || value.contains("재무")) return "financial";
    return "";
  }

  private String safe(String value) {
    return value == null ? "" : value;
  }

  private String severity(int score) {
    if (score >= 85) return Severity.green.name();
    if (score >= 70) return Severity.yellow.name();
    return Severity.red.name();
  }

  private int clamp(float value) {
    return Math.max(0, Math.min(100, Math.round(value)));
  }
}

record ExpectedDocument(String type, String label) {}

@Service
class EvaluationService {
  private static final List<String> REQUIRED_FIELDS = List.of("businessNumber", "representative", "address", "issueDate", "expiryDate", "revenue", "debt", "equity", "debtRatio");

  private final ObjectMapper objectMapper;
  private final DocumentExtractionService extraction;
  private final RuleEngineService rules;
  private final QualityService quality;
  private final NormalizationService normalization;
  private final Path datasetRoot;

  EvaluationService(ObjectMapper objectMapper, DocumentExtractionService extraction, RuleEngineService rules, QualityService quality, NormalizationService normalization) {
    this.objectMapper = objectMapper;
    this.extraction = extraction;
    this.rules = rules;
    this.quality = quality;
    this.normalization = normalization;
    this.datasetRoot = resolveDatasetRoot();
  }

  EvaluationRunResponse run() {
    if (!Files.isDirectory(datasetRoot)) {
      return new EvaluationRunResponse(0, 0, 0, Map.of(), List.of("dataset directory is missing"));
    }
    int caseCount = 0;
    int documentCount = 0;
    Map<String, Integer> correct = new LinkedHashMap<>();
    Map<String, Integer> total = new LinkedHashMap<>();
    List<String> warnings = new ArrayList<>();
    try (var stream = Files.list(datasetRoot)) {
      for (Path caseDir : stream.filter(Files::isDirectory).sorted().toList()) {
        Path groundTruth = caseDir.resolve("ground_truth.json");
        if (!Files.exists(groundTruth)) continue;
        caseCount++;
        List<DocumentFile> documents = new ArrayList<>();
        for (Path documentPath : evaluationDocuments(caseDir)) {
          byte[] bytes = Files.readAllBytes(documentPath);
          String fileName = documentPath.getFileName().toString();
          documents.add(extraction.analyzeDeterministic(
              fileName,
              "dataset/" + caseDir.getFileName() + "/" + fileName,
              mimeType(fileName),
              bytes.length,
              bytes,
              documentTypeHint(fileName),
              "dataset evaluation"
          ));
          documentCount++;
        }
        JsonNode root = objectMapper.readTree(groundTruth.toFile());
        ReviewCase review = new ReviewCase(new Organization("dataset", PlanType.BUSINESS));
        documents.forEach(review::addDocument);
        rules.evaluate(documents).forEach(review::addValidation);
        QualityResponse snapshot = quality.assess(review);
        if (snapshot.overallScore() < 70 && warnings.size() < 50) {
          warnings.add(caseDir.getFileName() + " quality below target: " + snapshot.overallScore());
        }
        Map<String, String> actual = actualFields(documents);
        for (String field : REQUIRED_FIELDS) {
          total.merge(field, 1, Integer::sum);
          String expected = root.path("fields").path(field).asText("");
          String observed = actual.getOrDefault(field, "");
          if (matchesField(field, expected, observed)) {
            correct.merge(field, 1, Integer::sum);
          } else if (warnings.size() < 50) {
            warnings.add(caseDir.getFileName() + " " + field + " mismatch expected=[" + expected + "] actual=[" + observed + "]");
          }
        }
      }
    } catch (IOException error) {
      return new EvaluationRunResponse(caseCount, documentCount, 0, Map.of(), List.of(error.getMessage()));
    }
    Map<String, Double> accuracy = new LinkedHashMap<>();
    for (String field : REQUIRED_FIELDS) {
      int denominator = Math.max(1, total.getOrDefault(field, 0));
      accuracy.put(field, round2((correct.getOrDefault(field, 0) * 100d) / denominator));
    }
    double overallAccuracy = accuracy.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);
    return new EvaluationRunResponse(caseCount, documentCount, round2(overallAccuracy), accuracy, warnings);
  }

  private List<Path> evaluationDocuments(Path caseDir) throws IOException {
    try (var files = Files.list(caseDir)) {
      List<Path> candidates = files
          .filter(Files::isRegularFile)
          .filter(path -> !path.getFileName().toString().equals("ground_truth.json"))
          .sorted()
          .toList();
      List<Path> pdfs = candidates.stream().filter(path -> lowerName(path).endsWith(".pdf")).toList();
      if (!pdfs.isEmpty()) return pdfs;
      return candidates.stream().filter(path -> lowerName(path).endsWith(".txt")).toList();
    }
  }

  private String mimeType(String fileName) {
    String lower = fileName.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".pdf")) return "application/pdf";
    if (lower.endsWith(".png")) return "image/png";
    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
    return "text/plain";
  }

  private String lowerName(Path path) {
    return path.getFileName().toString().toLowerCase(Locale.ROOT);
  }

  private Map<String, String> actualFields(List<DocumentFile> documents) {
    Map<String, String> actual = new LinkedHashMap<>();
    putIfPresent(actual, "businessNumber", firstValue(documents, field -> !normalization.businessNumber(field.canonicalValue()).isBlank()));
    putIfPresent(actual, "representative", firstValue(documents, field -> labelContains(field, "representative", "taxpayer", "대표", "납세자", "성명")));
    putIfPresent(actual, "address", firstValue(documents, field -> labelContains(field, "address", "premises", "주소", "소재")));
    putIfPresent(actual, "issueDate", firstValue(documents, field -> labelContains(field, "issue", "발급", "접수", "신청")));
    putIfPresent(actual, "expiryDate", firstValue(documents, field -> labelContains(field, "valid", "expiry", "유효", "만료")));
    putIfPresent(actual, "revenue", firstValue(documents, field -> labelContains(field, "revenue", "sales", "매출")));
    putIfPresent(actual, "debt", firstValue(documents, field -> labelContains(field, "debt", "부채") && !labelContains(field, "ratio", "비율")));
    putIfPresent(actual, "equity", firstValue(documents, field -> labelContains(field, "equity", "capital", "자본")));
    putIfPresent(actual, "debtRatio", firstValue(documents, field -> labelContains(field, "debt ratio", "ratio", "부채비율")));
    return actual;
  }

  private String firstValue(List<DocumentFile> documents, Predicate<ExtractedField> predicate) {
    return documents.stream()
        .flatMap(document -> document.fields.stream())
        .filter(predicate)
        .map(ExtractedField::canonicalValue)
        .filter(value -> value != null && !value.isBlank() && !"미확인".equals(value))
        .findFirst()
        .orElse("");
  }

  private boolean labelContains(ExtractedField field, String... needles) {
    String key = (safe(field.label) + " " + safe(field.evidence)).toLowerCase(Locale.ROOT);
    for (String needle : needles) {
      if (key.contains(needle.toLowerCase(Locale.ROOT))) return true;
    }
    return false;
  }

  private void putIfPresent(Map<String, String> values, String key, String value) {
    if (value != null && !value.isBlank()) values.put(key, value);
  }

  private boolean matchesField(String field, String expected, String actual) {
    if (expected == null || expected.isBlank()) return actual == null || actual.isBlank();
    if (actual == null || actual.isBlank()) return false;
    return switch (field) {
      case "businessNumber" -> normalization.businessNumber(expected).equals(normalization.businessNumber(actual));
      case "representative" -> normalization.name(expected).equalsIgnoreCase(normalization.name(actual));
      case "address" -> normalization.addressSimilarity(expected, actual) >= 80;
      case "issueDate", "expiryDate" -> normalization.date(expected).equals(normalization.date(actual));
      case "revenue", "debt", "equity" -> money(expected).equals(money(actual));
      case "debtRatio" -> Math.abs(normalization.percent(expected) - normalization.percent(actual)) <= 0.5;
      default -> expected.trim().equalsIgnoreCase(actual.trim());
    };
  }

  private String money(String value) {
    Matcher matcher = Pattern.compile("-?\\d+(?:,\\d{3})*(?:\\.\\d+)?|-?\\d+(?:\\.\\d+)?").matcher(safe(value));
    if (!matcher.find()) return "";
    return matcher.group().replace(",", "").replaceAll("\\.0+$", "");
  }

  private String documentTypeHint(String fileName) {
    String lower = fileName.toLowerCase(Locale.ROOT);
    if (lower.contains("business_registration")) return "사업자등록증";
    if (lower.contains("national_tax")) return "국세 납세증명서";
    if (lower.contains("local_tax")) return "지방세 납세증명서";
    if (lower.contains("lease_contract")) return "임대차계약서";
    if (lower.contains("financial_statement")) return "재무제표 최근 2개년";
    if (lower.contains("vat")) return "부가가치세 과세표준증명";
    return "";
  }

  private String safe(String value) {
    return value == null ? "" : value;
  }

  private double round2(double value) {
    return Math.round(value * 100d) / 100d;
  }

  private Path resolveDatasetRoot() {
    for (Path candidate : List.of(Path.of("dataset"), Path.of("..", "dataset"), Path.of("D:", "AI_Saas", "dataset"))) {
      if (Files.isDirectory(candidate)) return candidate;
    }
    return Path.of("dataset");
  }
}
