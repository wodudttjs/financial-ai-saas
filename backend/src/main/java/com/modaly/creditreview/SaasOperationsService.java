package com.modaly.creditreview;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TenantResolutionService {
  private final OrganizationRepository organizations;
  private final UserAccountRepository users;
  private final ApiClientRepository apiClients;

  TenantResolutionService(OrganizationRepository organizations, UserAccountRepository users, ApiClientRepository apiClients) {
    this.organizations = organizations;
    this.users = users;
    this.apiClients = apiClients;
  }

  Organization resolve(Principal principal, String apiKey) {
    if (apiKey != null && !apiKey.isBlank()) {
      Optional<ApiClient> client = apiClient(apiKey);
      if (client.isPresent()) {
        ApiClient apiClient = client.get();
        apiClient.lastUsedAt = OffsetDateTime.now();
        apiClients.save(apiClient);
        return apiClient.organization;
      }
      throw new SecurityException("API 키가 올바르지 않습니다.");
    }
    if (principal != null) {
      return users.findByEmail(principal.getName())
          .map(user -> user.organization)
          .orElseThrow(() -> new SecurityException("사용자를 찾을 수 없습니다."));
    }
    return organizations.findAll().stream()
        .findFirst()
        .orElseGet(() -> organizations.save(new Organization("Modaly Demo Organization", PlanType.BUSINESS)));
  }

  private Optional<ApiClient> apiClient(String apiKey) {
    String prefix = ApiKeyService.prefix(apiKey);
    if (prefix.isBlank()) return Optional.empty();
    String hash = ApiKeyService.hash(apiKey);
    return apiClients.findByKeyPrefix(prefix)
        .filter(client -> client.status == ApiClientStatus.active)
        .filter(client -> client.keyHash.equals(hash));
  }
}

@Service
class ApiKeyService {
  private static final SecureRandom RANDOM = new SecureRandom();
  private final ApiClientRepository apiClients;

  ApiKeyService(ApiClientRepository apiClients) {
    this.apiClients = apiClients;
  }

  List<ApiClientResponse> list(Organization organization) {
    return apiClients.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .map(client -> new ApiClientResponse(client.id, client.name, client.keyPrefix, client.status.name(), client.createdAt, client.lastUsedAt))
        .toList();
  }

  ApiClientCreateResponse create(Organization organization, String name) {
    String apiKey = generateKey();
    ApiClient client = apiClients.save(new ApiClient(
        organization,
        name == null || name.isBlank() ? "Production API" : name.trim(),
        prefix(apiKey),
        hash(apiKey)
    ));
    return new ApiClientCreateResponse(client.id, client.name, apiKey, client.keyPrefix);
  }

  private String generateKey() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return "mk_live_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String prefix(String apiKey) {
    if (apiKey == null || apiKey.length() < 20) return "";
    return apiKey.substring(0, 20);
  }

  static String hash(String apiKey) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(apiKey.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception error) {
      throw new IllegalStateException("API 키 해시에 실패했습니다.", error);
    }
  }
}

@Service
class ImmutableAuditService {
  private final ImmutableAuditLogRepository auditLogs;

  ImmutableAuditService(ImmutableAuditLogRepository auditLogs) {
    this.auditLogs = auditLogs;
  }

  void append(Organization organization, ReviewCase review, String event, String actor, String detail) {
    String previous = auditLogs.findTopByOrganizationOrderByCreatedAtDesc(organization)
        .map(log -> log.hash)
        .orElse("GENESIS");
    String hash = hash(previous + "|" + organization.id + "|" + (review == null ? "" : review.id) + "|" + event + "|" + actor + "|" + detail + "|" + OffsetDateTime.now());
    auditLogs.save(new ImmutableAuditLog(organization, review, event, actor, detail, previous, hash));
  }

  List<AuditResponse> recent(Organization organization, int limit) {
    return auditLogs.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .limit(limit)
        .map(log -> new AuditResponse(log.id, log.createdAt.toString(), log.event, log.actor, log.detail))
        .toList();
  }

  private String hash(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception error) {
      throw new IllegalStateException("감사 로그 해시에 실패했습니다.", error);
    }
  }
}

@Service
class SaasOperationsService {
  private static final List<String> REQUIRED_PACKAGE_DOCUMENTS = List.of("사업자등록증", "국세 납세증명서", "지방세 납세증명서", "임대차계약서", "재무제표 최근 2개년", "부가가치세 과세표준증명");

  private final ReviewCaseRepository reviews;
  private final ReviewPackageRepository packages;
  private final AssignmentRepository assignments;
  private final ApprovalRepository approvals;
  private final UsageCounterRepository usageCounters;
  private final UsageEventRepository usageEvents;
  private final BillingAccountRepository billingAccounts;
  private final TenantPolicyRepository tenantPolicies;
  private final WebhookEndpointRepository webhooks;
  private final ReviewService reviewService;
  private final ReviewMapper mapper;
  private final QualityService quality;
  private final ImmutableAuditService audit;

  SaasOperationsService(ReviewCaseRepository reviews, ReviewPackageRepository packages, AssignmentRepository assignments, ApprovalRepository approvals, UsageCounterRepository usageCounters, UsageEventRepository usageEvents, BillingAccountRepository billingAccounts, TenantPolicyRepository tenantPolicies, WebhookEndpointRepository webhooks, ReviewService reviewService, ReviewMapper mapper, QualityService quality, ImmutableAuditService audit) {
    this.reviews = reviews;
    this.packages = packages;
    this.assignments = assignments;
    this.approvals = approvals;
    this.usageCounters = usageCounters;
    this.usageEvents = usageEvents;
    this.billingAccounts = billingAccounts;
    this.tenantPolicies = tenantPolicies;
    this.webhooks = webhooks;
    this.reviewService = reviewService;
    this.mapper = mapper;
    this.quality = quality;
    this.audit = audit;
  }

  @Transactional
  ReviewResponse createReviewCase(Organization organization, CreateReviewCaseRequest request) {
    ReviewCase review = new ReviewCase(organization);
    review.companyName = value(request == null ? null : request.companyName(), "검토 대기");
    review.businessNumber = value(request == null ? null : request.businessNumber(), "미확인");
    review.loanPurpose = value(request == null ? null : request.memo(), "검토 메모 없음");
    review.assigneeName = value(request == null ? null : request.assignee(), "미배정");
    review.approvalStatus = ApprovalStatus.draft;
    review.addAudit("검토 패키지 생성", "담당자", "국내 여신 서류 패키지 검토 건 생성");
    ReviewCase saved = reviews.save(review);
    packages.save(new ReviewPackage(organization, saved, saved.companyName + " 여신 서류 패키지"));
    if (!"미배정".equals(saved.assigneeName)) {
      assignments.save(new Assignment(saved, saved.assigneeName));
    }
    recordUsage(organization, saved, "case_created", 1, "");
    audit.append(organization, saved, "검토 패키지 생성", "담당자", saved.companyName);
    seedTenantDefaults(organization);
    return mapper.toResponse(saved);
  }

  @Transactional(readOnly = true)
  List<ReviewCaseSummaryResponse> cases(Organization organization, String query, String status) {
    String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
    String stage = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
    return reviews.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .filter(review -> needle.isBlank()
            || safe(review.companyName).toLowerCase(Locale.ROOT).contains(needle)
            || safe(review.businessNumber).contains(needle)
            || safe(review.apiRequestId).toLowerCase(Locale.ROOT).contains(needle))
        .filter(review -> stage.isBlank()
            || review.stage.name().toLowerCase(Locale.ROOT).equals(stage)
            || review.approvalStatus.name().toLowerCase(Locale.ROOT).equals(stage))
        .map(this::summary)
        .toList();
  }

  @Transactional(readOnly = true)
  EvidenceResponse evidence(Organization organization, UUID reviewId) {
    ReviewCase review = reviews.findDetailedByIdAndOrganization(reviewId, organization)
        .orElseThrow(() -> new IllegalArgumentException("검토 건을 찾을 수 없습니다."));
    List<DocumentEvidenceResponse> documents = review.documents.stream()
        .map(document -> new DocumentEvidenceResponse(
            document.id,
            document.fileName,
            document.documentType,
            document.sourceSafe,
            document.fields.stream().map(this::field).toList(),
            review.validations.stream()
                .filter(rule -> evidenceMentions(rule, document))
                .map(this::rule)
                .toList()
        ))
        .toList();
    return new EvidenceResponse(review.id, documents);
  }

  @Transactional
  ReviewResponse approve(Organization organization, UUID reviewId, ApprovalRequest request) {
    ReviewCase review = reviews.findDetailedByIdAndOrganization(reviewId, organization)
        .orElseThrow(() -> new IllegalArgumentException("검토 건을 찾을 수 없습니다."));
    if (review.stage.ordinal() < ReviewStage.VERIFIED.ordinal()) {
      throw new IllegalArgumentException("룰 검증 완료 후 담당자 승인을 진행할 수 있습니다.");
    }
    String approver = value(request == null ? null : request.approver(), "담당자");
    String comment = value(request == null ? null : request.comment(), "담당자 최종 확인 완료");
    review.approvalStatus = ApprovalStatus.approved;
    review.approverName = approver;
    review.approvedAt = OffsetDateTime.now();
    review.addApproval(new Approval(review, approver, ApprovalStatus.approved, comment));
    review.validations.removeIf(result -> result.ruleId.equals("human-approval"));
    review.addValidation(new ValidationResult("human-approval", Severity.green, "담당자 최종 승인 완료", "담당자가 OCR, 룰 검증, 체크리스트 결과를 확인했습니다.", "approval workflow", "승인 이력과 감사 로그 보관"));
    review.addAudit("담당자 승인", approver, comment);
    approvals.save(review.approvals.get(review.approvals.size() - 1));
    recordUsage(organization, review, "human_approval", 1, review.apiRequestId);
    audit.append(organization, review, "담당자 승인", approver, comment);
    return mapper.toResponse(review);
  }

  @Transactional
  ReviewResponse apiExtraction(Organization organization, List<org.springframework.web.multipart.MultipartFile> files, int redactionCount, String caseMemo, List<String> documentTypes, String apiRequestId) {
    ReviewResponse response = reviewService.createFromUploadForOrganization(organization, files, redactionCount, caseMemo, documentTypes, apiRequestId);
    ReviewCase review = reviews.findDetailedByIdAndOrganization(response.id(), organization)
        .orElseThrow(() -> new IllegalArgumentException("검토 건을 찾을 수 없습니다."));
    review.apiRequestId = apiRequestId;
    recordUsage(organization, review, "api_extraction", 1, apiRequestId);
    audit.append(organization, review, "API 추출 요청", "API", "외부 API 요청 ID " + apiRequestId);
    return mapper.toResponse(review);
  }

  @Transactional(readOnly = true)
  UsageResponse usage(Organization organization) {
    seedTenantDefaults(organization);
    String month = YearMonth.now().toString();
    UsageCounter counter = usageCounters.findByOrganizationAndYearMonth(organization, month).orElseGet(() -> new UsageCounter(organization, month));
    OffsetDateTime monthStart = YearMonth.now().atDay(1).atStartOfDay().atOffset(OffsetDateTime.now().getOffset());
    List<UsageEvent> events = usageEvents.findByOrganizationAndCreatedAtAfter(organization, monthStart);
    int apiCalls = events.stream().filter(event -> event.eventType.startsWith("api_")).mapToInt(event -> event.quantity).sum();
    int reports = events.stream().filter(event -> event.eventType.equals("report_generation")).mapToInt(event -> event.quantity).sum();
    BillingAccount billing = billingAccounts.findByOrganization(organization).orElseGet(() -> new BillingAccount(organization, "billing@modaly.local"));
    int used = counter.reviewCount + apiCalls;
    return new UsageResponse(
        organization.name,
        organization.plan,
        month,
        counter.reviewCount,
        counter.downloadCount,
        apiCalls,
        reports,
        billing.monthlyQuota,
        billing.overageUnitPriceKrw,
        Math.max(0, billing.monthlyQuota - used),
        events.stream()
            .sorted(Comparator.comparing((UsageEvent event) -> event.createdAt).reversed())
            .limit(20)
            .map(event -> new UsageEventResponse(event.eventType, event.quantity, event.apiRequestId, event.createdAt))
            .toList()
    );
  }

  @Transactional
  WebhookTestResponse testWebhook(Organization organization, String url) {
    seedTenantDefaults(organization);
    WebhookEndpoint endpoint = webhooks.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .filter(item -> item.url.equals(url))
        .findFirst()
        .orElseGet(() -> webhooks.save(new WebhookEndpoint(organization, url, secret())));
    endpoint.lastTestedAt = OffsetDateTime.now();
    try {
      HttpRequest request = HttpRequest.newBuilder(URI.create(url))
          .timeout(java.time.Duration.ofSeconds(5))
          .header("Content-Type", "application/json")
          .header("X-Modaly-Webhook-Test", "true")
          .POST(HttpRequest.BodyPublishers.ofString("{\"event\":\"webhook.test\",\"source\":\"modaly\"}"))
          .build();
      HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      endpoint.lastTestStatus = response.statusCode() >= 200 && response.statusCode() < 300 ? "success" : "http_" + response.statusCode();
    } catch (Exception error) {
      endpoint.lastTestStatus = "failed: " + error.getMessage();
    }
    webhooks.save(endpoint);
    audit.append(organization, null, "웹훅 테스트", "관리자", endpoint.url + " -> " + endpoint.lastTestStatus);
    return new WebhookTestResponse(endpoint.lastTestStatus, "웹훅 테스트 이벤트를 전송했습니다.", endpoint.lastTestedAt);
  }

  @Transactional(readOnly = true)
  List<WebhookEndpointResponse> webhooks(Organization organization) {
    return webhooks.findByOrganizationOrderByCreatedAtDesc(organization).stream()
        .map(endpoint -> new WebhookEndpointResponse(endpoint.id, endpoint.url, endpoint.enabled, endpoint.createdAt, endpoint.lastTestedAt, endpoint.lastTestStatus))
        .toList();
  }

  @Transactional(readOnly = true)
  TenantPolicyResponse tenantPolicy(Organization organization) {
    TenantPolicy policy = tenantPolicies.findByOrganization(organization).orElseGet(() -> new TenantPolicy(organization));
    return new TenantPolicyResponse(policy.retentionDays, policy.requireApprovalBeforeDownload, policy.piiPreviewAllowed, policy.webhookEnabled);
  }

  @Transactional(readOnly = true)
  OperationsOverviewResponse overview(Organization organization) {
    List<ReviewCaseSummaryResponse> recent = cases(organization, "", "");
    int pending = (int) recent.stream().filter(item -> !"REPORT_READY".equals(item.stage()) && !"approved".equals(item.approvalStatus())).count();
    int redYellow = recent.stream().mapToInt(ReviewCaseSummaryResponse::issueCount).sum();
    int delayed = (int) recent.stream()
        .filter(item -> item.createdAt() != null && item.createdAt().isBefore(OffsetDateTime.now().minusHours(24)))
        .filter(item -> !"approved".equals(item.approvalStatus()))
        .count();
    UsageResponse usage = usage(organization);
    int failedOcr = recent.isEmpty() ? 0 : (int) Math.round(recent.stream().filter(item -> "red".equals(item.severity())).count() * 100d / recent.size());
    return new OperationsOverviewResponse(
        pending,
        redYellow,
        delayed,
        usage.reviewCount() + usage.apiCalls(),
        failedOcr,
        recent.stream().limit(8).toList(),
        audit.recent(organization, 8)
    );
  }

  private ReviewCaseSummaryResponse summary(ReviewCase review) {
    QualityResponse snapshot = quality.assess(review);
    int issues = (int) review.validations.stream().filter(rule -> rule.severity != Severity.green).count();
    return new ReviewCaseSummaryResponse(
        review.id,
        review.companyName,
        review.businessNumber,
        review.stage.name(),
        review.approvalStatus.name(),
        review.reportStatus.name(),
        snapshot.severity(),
        snapshot.overallScore(),
        review.documents.size(),
        issues,
        review.assigneeName,
        review.approverName,
        review.apiRequestId,
        review.createdAt,
        review.updatedAt
    );
  }

  private FieldResponse field(ExtractedField field) {
    return new FieldResponse(field.id, field.label, field.effectiveValue(), field.canonicalValue(), field.evidence, field.confidence, field.bboxRaw, field.severity.name(), field.pageNumber, field.bboxX, field.bboxY, field.bboxWidth, field.bboxHeight, field.sourceText, field.bboxSource, field.needsHumanReview || field.severity != Severity.green || !field.hasUsableBbox(), field.editedBy, field.editedAt);
  }

  private RuleResponse rule(ValidationResult result) {
    return new RuleResponse(result.ruleId, result.severity.name(), result.title, result.detail, result.evidence, result.ownerAction, result.scoreImpact);
  }

  private boolean evidenceMentions(ValidationResult rule, DocumentFile document) {
    String haystack = (safe(rule.evidence) + " " + safe(rule.detail) + " " + safe(rule.title)).toLowerCase(Locale.ROOT);
    String type = (safe(document.documentType) + " " + safe(document.label)).toLowerCase(Locale.ROOT);
    return type.isBlank()
        || haystack.contains("p.1")
        || type.contains("사업자") && haystack.contains("사업자")
        || type.contains("국세") && haystack.contains("national")
        || type.contains("지방세") && haystack.contains("local")
        || type.contains("임대") && haystack.contains("lease")
        || type.contains("재무") && haystack.contains("재무");
  }

  private void seedTenantDefaults(Organization organization) {
    tenantPolicies.findByOrganization(organization).orElseGet(() -> tenantPolicies.save(new TenantPolicy(organization)));
    billingAccounts.findByOrganization(organization).orElseGet(() -> billingAccounts.save(new BillingAccount(organization, "billing@modaly.local")));
  }

  private void recordUsage(Organization organization, ReviewCase review, String eventType, int quantity, String apiRequestId) {
    usageEvents.save(new UsageEvent(organization, review, eventType, Math.max(1, quantity), apiRequestId == null ? "" : apiRequestId));
  }

  private String secret() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  private String value(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value.trim();
  }

  private String safe(String value) {
    return value == null ? "" : value;
  }

  List<String> requiredPackageDocuments() {
    return new ArrayList<>(REQUIRED_PACKAGE_DOCUMENTS);
  }
}
