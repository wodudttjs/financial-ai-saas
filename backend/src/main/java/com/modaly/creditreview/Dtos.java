package com.modaly.creditreview;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

record LoginRequest(String email, String password) {}

record LoginResponse(String token, UserResponse user) {}

record UserResponse(UUID id, String email, String role, String organizationName, PlanType plan) {}

record CaseInfoResponse(
    String companyName,
    String representative,
    String businessNumber,
    String loanPurpose,
    String owner
) {}

record ReviewResponse(
    UUID id,
    String stage,
    String reportStatus,
    PlanType plan,
    int piiRedactionCount,
    CaseInfoResponse caseInfo,
    List<DocumentResponse> documents,
    List<RuleResponse> rules,
    List<ChecklistResponse> checklist,
    List<AuditResponse> auditEvents,
    List<ArtifactResponse> artifacts
) {}

record ReviewCaseSummaryResponse(
    UUID id,
    String companyName,
    String businessNumber,
    String stage,
    String approvalStatus,
    String reportStatus,
    String severity,
    int overallScore,
    int documentCount,
    int issueCount,
    String assignee,
    String approver,
    String apiRequestId,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}

record DocumentResponse(
    UUID id,
    String type,
    String fileName,
    String mimeType,
    String sourceUrl,
    boolean sourceAvailable,
    String sourceUnavailableReason,
    String label,
    int confidence,
    String status,
    String severity,
    String previewText,
    List<FieldResponse> fields
) {}

record FieldResponse(
    UUID id,
    String label,
    String value,
    String normalizedValue,
    String evidence,
    int confidence,
    String bbox,
    String severity,
    int page,
    double bboxX,
    double bboxY,
    double bboxWidth,
    double bboxHeight,
    String sourceText,
    String bboxSource,
    boolean needsHumanReview,
    String editedBy,
    OffsetDateTime editedAt
) {}

record RuleResponse(
    String id,
    String severity,
    String title,
    String detail,
    String evidence,
    String ownerAction,
    int scoreImpact
) {}

record QualityResponse(
    int ocrScore,
    int ruleScore,
    int overallScore,
    String severity,
    String mode,
    List<String> missingDocuments,
    List<String> blockingRules,
    List<QualityMetricResponse> metrics
) {}

record QualityMetricResponse(String label, int score, String severity, String detail) {}

record RuleThresholdResponse(String ruleId, double green, double yellow, double red, String unit) {}

record RuleThresholdUpdateRequest(Double green, Double yellow, Double red) {}

record EvaluationRunResponse(
    int caseCount,
    int documentCount,
    double overallAccuracy,
    java.util.Map<String, Double> fieldAccuracy,
    List<String> warnings
) {}

record EvidenceResponse(
    UUID reviewId,
    List<DocumentEvidenceResponse> documents
) {}

record DocumentEvidenceResponse(
    UUID documentId,
    String fileName,
    String documentType,
    boolean sourceAvailable,
    List<FieldResponse> fields,
    List<RuleResponse> relatedRules
) {}

record CreateReviewCaseRequest(String companyName, String businessNumber, String memo, String assignee) {}

record ApprovalRequest(String approver, String comment) {}

record UsageResponse(
    String organizationName,
    PlanType plan,
    String yearMonth,
    int reviewCount,
    int downloadCount,
    int apiCalls,
    int reportGenerations,
    int monthlyQuota,
    int overageUnitPriceKrw,
    int remainingQuota,
    List<UsageEventResponse> recentEvents
) {}

record UsageEventResponse(String eventType, int quantity, String apiRequestId, OffsetDateTime createdAt) {}

record ApiClientResponse(UUID id, String name, String keyPrefix, String status, OffsetDateTime createdAt, OffsetDateTime lastUsedAt) {}

record ApiClientCreateRequest(String name) {}

record ApiClientCreateResponse(UUID id, String name, String apiKey, String keyPrefix) {}

record WebhookEndpointResponse(UUID id, String url, boolean enabled, OffsetDateTime createdAt, OffsetDateTime lastTestedAt, String lastTestStatus) {}

record WebhookTestRequest(String url) {}

record WebhookTestResponse(String status, String detail, OffsetDateTime testedAt) {}

record TenantPolicyResponse(int retentionDays, boolean requireApprovalBeforeDownload, boolean piiPreviewAllowed, boolean webhookEnabled) {}

record OperationsOverviewResponse(
    int pendingReviews,
    int redYellowQueue,
    int slaDelayed,
    int monthlyUsage,
    int ocrFailureRate,
    List<ReviewCaseSummaryResponse> recentCases,
    List<AuditResponse> recentAudit
) {}

record ChecklistResponse(UUID id, String label, boolean checked) {}

record AuditResponse(UUID id, String time, String event, String actor, String detail) {}

record ArtifactResponse(UUID id, String artifactId, String fileName, String label, String mimeType, OffsetDateTime createdAt) {}

record ClassificationUpdateRequest(String label) {}

record FieldUpdateRequest(String value) {}

record ChecklistUpdateRequest(boolean checked) {}

record ErrorResponse(String message) {}
