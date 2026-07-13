package com.modaly.creditreview;

import jakarta.validation.Valid;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/auth")
class AuthController {
  private final UserAccountRepository users;
  private final PasswordEncoder passwordEncoder;
  private final JwtService jwtService;

  AuthController(UserAccountRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
    this.users = users;
    this.passwordEncoder = passwordEncoder;
    this.jwtService = jwtService;
  }

  @PostMapping("/login")
  LoginResponse login(@Valid @RequestBody LoginRequest request) {
    UserAccount user = users.findByEmail(request.email())
        .filter(candidate -> passwordEncoder.matches(request.password(), candidate.passwordHash))
        .orElseThrow(() -> new SecurityException("이메일 또는 비밀번호가 올바르지 않습니다."));
    return new LoginResponse(jwtService.issue(user.email), toUser(user));
  }

  @GetMapping("/me")
  UserResponse me(Principal principal) {
    if (principal == null) {
      return users.findAll().stream()
          .findFirst()
          .map(this::toUser)
          .orElseGet(() -> new UserResponse(UUID.randomUUID(), "open-access@modaly.local", "ROLE_ADMIN", "Modaly Demo Organization", PlanType.BUSINESS));
    }
    return users.findByEmail(principal.getName())
        .map(this::toUser)
        .orElseThrow(() -> new SecurityException("사용자를 찾을 수 없습니다."));
  }

  private UserResponse toUser(UserAccount user) {
    String organizationName = user.organization == null || user.organization.name == null || user.organization.name.isBlank()
        ? "Modaly Demo Organization"
        : user.organization.name;
    PlanType plan = user.organization == null ? PlanType.BUSINESS : user.organization.plan;
    return new UserResponse(user.id, user.email, user.role, organizationName, plan);
  }
}

@RestController
@RequestMapping("/api")
class ReviewController {
  private final ReviewService reviews;
  private final RuleThresholdService thresholds;
  private final EvaluationService evaluations;
  private final TenantResolutionService tenants;
  private final SaasOperationsService operations;
  private final ApiKeyService apiKeys;
  private final ImmutableAuditService immutableAudit;

  ReviewController(ReviewService reviews, RuleThresholdService thresholds, EvaluationService evaluations, TenantResolutionService tenants, SaasOperationsService operations, ApiKeyService apiKeys, ImmutableAuditService immutableAudit) {
    this.reviews = reviews;
    this.thresholds = thresholds;
    this.evaluations = evaluations;
    this.tenants = tenants;
    this.operations = operations;
    this.apiKeys = apiKeys;
    this.immutableAudit = immutableAudit;
  }

  @GetMapping("/health")
  Map<String, Object> health() {
    return Map.of("ok", true, "service", "credit-review-api", "time", OffsetDateTime.now().toString());
  }

  @PostMapping(path = "/reviews", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  ResponseEntity<ReviewResponse> upload(
      @RequestParam("files") List<MultipartFile> files,
      @RequestParam(value = "redactionCount", defaultValue = "0") int redactionCount,
      @RequestParam(value = "caseMemo", defaultValue = "") String caseMemo,
      @RequestParam(value = "documentTypes", required = false) List<String> documentTypes
  ) {
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(reviews.createFromUpload(files, redactionCount, caseMemo, documentTypes));
  }

  @GetMapping("/operations/overview")
  OperationsOverviewResponse overview(Principal principal, @RequestHeader(value = "X-API-Key", required = false) String apiKey) {
    return operations.overview(tenants.resolve(principal, apiKey));
  }

  @GetMapping("/review-cases")
  List<ReviewCaseSummaryResponse> reviewCases(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @RequestParam(value = "query", defaultValue = "") String query,
      @RequestParam(value = "status", defaultValue = "") String status
  ) {
    return operations.cases(tenants.resolve(principal, apiKey), query, status);
  }

  @PostMapping("/review-cases")
  ResponseEntity<ReviewResponse> createReviewCase(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @RequestBody(required = false) CreateReviewCaseRequest request
  ) {
    return ResponseEntity.status(HttpStatus.CREATED).body(operations.createReviewCase(tenants.resolve(principal, apiKey), request));
  }

  @PostMapping(path = "/review-cases/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  ResponseEntity<ReviewResponse> addReviewCaseDocuments(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable UUID id,
      @RequestParam("files") List<MultipartFile> files,
      @RequestParam(value = "redactionCount", defaultValue = "0") int redactionCount,
      @RequestParam(value = "caseMemo", defaultValue = "") String caseMemo,
      @RequestParam(value = "documentTypes", required = false) List<String> documentTypes
  ) {
    Organization organization = tenants.resolve(principal, apiKey);
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(reviews.addDocumentsForOrganization(organization, id, files, redactionCount, caseMemo, documentTypes));
  }

  @PostMapping("/review-cases/{id}/run")
  ReviewResponse runReviewCase(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable UUID id
  ) {
    Organization organization = tenants.resolve(principal, apiKey);
    reviews.getForOrganization(id, organization);
    return reviews.runAnalysis(id);
  }

  @PostMapping("/review-cases/{id}/approve")
  ReviewResponse approveReviewCase(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable UUID id,
      @RequestBody(required = false) ApprovalRequest request
  ) {
    return operations.approve(tenants.resolve(principal, apiKey), id, request);
  }

  @GetMapping("/review-cases/{id}/evidence")
  EvidenceResponse evidence(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable UUID id
  ) {
    return operations.evidence(tenants.resolve(principal, apiKey), id);
  }

  @PostMapping(path = "/v1/extractions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  ResponseEntity<ReviewResponse> apiExtraction(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @RequestParam("files") List<MultipartFile> files,
      @RequestParam(value = "redactionCount", defaultValue = "0") int redactionCount,
      @RequestParam(value = "caseMemo", defaultValue = "") String caseMemo,
      @RequestParam(value = "documentTypes", required = false) List<String> documentTypes,
      @RequestHeader(value = "X-Request-Id", required = false) String requestId
  ) {
    String apiRequestId = requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId;
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(operations.apiExtraction(tenants.resolve(principal, apiKey), files, redactionCount, caseMemo, documentTypes, apiRequestId));
  }

  @GetMapping("/v1/extractions/{id}")
  ReviewResponse apiExtractionStatus(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable UUID id
  ) {
    return reviews.getForOrganization(id, tenants.resolve(principal, apiKey));
  }

  @GetMapping("/usage")
  UsageResponse usage(Principal principal, @RequestHeader(value = "X-API-Key", required = false) String apiKey) {
    return operations.usage(tenants.resolve(principal, apiKey));
  }

  @GetMapping("/api-clients")
  List<ApiClientResponse> apiClients(Principal principal, @RequestHeader(value = "X-API-Key", required = false) String apiKey) {
    return apiKeys.list(tenants.resolve(principal, apiKey));
  }

  @PostMapping("/api-clients")
  ApiClientCreateResponse createApiClient(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @RequestBody(required = false) ApiClientCreateRequest request
  ) {
    return apiKeys.create(tenants.resolve(principal, apiKey), request == null ? "Production API" : request.name());
  }

  @GetMapping("/webhooks")
  List<WebhookEndpointResponse> webhooks(Principal principal, @RequestHeader(value = "X-API-Key", required = false) String apiKey) {
    return operations.webhooks(tenants.resolve(principal, apiKey));
  }

  @PostMapping("/webhooks/test")
  WebhookTestResponse testWebhook(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @RequestBody WebhookTestRequest request
  ) {
    return operations.testWebhook(tenants.resolve(principal, apiKey), request.url());
  }

  @GetMapping("/tenant-policy")
  TenantPolicyResponse tenantPolicy(Principal principal, @RequestHeader(value = "X-API-Key", required = false) String apiKey) {
    return operations.tenantPolicy(tenants.resolve(principal, apiKey));
  }

  @GetMapping({"/reviews", "/reviews/"})
  List<ReviewResponse> list() {
    return reviews.list();
  }

  @GetMapping("/reviews/{id}")
  ReviewResponse get(@PathVariable UUID id) {
    return reviews.get(id);
  }

  @GetMapping("/reviews/{id}/quality")
  QualityResponse quality(@PathVariable UUID id) {
    return reviews.quality(id);
  }

  @GetMapping("/admin/rule-thresholds")
  List<RuleThresholdResponse> ruleThresholds() {
    return thresholds.list();
  }

  @PatchMapping("/admin/rule-thresholds/{ruleId}")
  RuleThresholdResponse updateRuleThreshold(
      Principal principal,
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      @PathVariable String ruleId,
      @RequestBody RuleThresholdUpdateRequest request
  ) {
    RuleThresholdResponse response = thresholds.update(ruleId, request);
    immutableAudit.append(tenants.resolve(principal, apiKey), null, "룰 임계치 변경", "관리자", ruleId + " green=" + response.green() + ", yellow=" + response.yellow() + ", red=" + response.red());
    return response;
  }

  @PostMapping("/evaluation/runs")
  EvaluationRunResponse runEvaluation() {
    return evaluations.run();
  }

  @PatchMapping("/reviews/{id}/documents/{documentId}/classification")
  ReviewResponse relabel(@PathVariable UUID id, @PathVariable UUID documentId, @RequestBody ClassificationUpdateRequest request) {
    return reviews.relabel(id, documentId, request.label());
  }

  @PatchMapping("/reviews/{id}/fields/{fieldId}")
  ReviewResponse updateField(@PathVariable UUID id, @PathVariable UUID fieldId, @RequestBody FieldUpdateRequest request) {
    return reviews.updateField(id, fieldId, request.value());
  }

  @PatchMapping("/reviews/{id}/documents/{documentId}/fields/{fieldId}")
  ReviewResponse updateNestedField(@PathVariable UUID id, @PathVariable UUID documentId, @PathVariable UUID fieldId, @RequestBody FieldUpdateRequest request) {
    return reviews.updateField(id, fieldId, request.value());
  }

  @PatchMapping("/reviews/{id}/checklist/{itemId}")
  ReviewResponse updateChecklist(@PathVariable UUID id, @PathVariable UUID itemId, @RequestBody ChecklistUpdateRequest request) {
    return reviews.updateChecklist(id, itemId, request.checked());
  }

  @PostMapping("/reviews/{id}/reports")
  ReviewResponse generateReports(@PathVariable UUID id) {
    return reviews.generateReports(id);
  }

  @GetMapping("/reviews/{id}/artifacts/{artifactId}")
  ResponseEntity<Resource> download(@PathVariable UUID id, @PathVariable String artifactId) {
    ArtifactDownload download = reviews.download(id, artifactId);
    String encoded = URLEncoder.encode(download.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(download.mimeType()))
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename(download.fileName(), StandardCharsets.UTF_8)
            .build()
            .toString() + "; filename*=UTF-8''" + encoded)
        .body(download.resource());
  }

  @GetMapping("/reviews/{id}/documents/{documentId}/source")
  ResponseEntity<Resource> sourceDocument(@PathVariable UUID id, @PathVariable UUID documentId) {
    ArtifactDownload download = reviews.downloadDocumentSource(id, documentId);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(download.mimeType()))
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
            .filename(download.fileName(), StandardCharsets.UTF_8)
            .build()
            .toString())
        .body(download.resource());
  }
}
