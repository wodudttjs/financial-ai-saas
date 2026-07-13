package com.modaly.creditreview;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

enum PlanType {
  FREE,
  PRO,
  BUSINESS,
  ENTERPRISE
}

enum Severity {
  green,
  yellow,
  red
}

enum ReviewStage {
  UPLOADED,
  MASKED,
  OCR_RUNNING,
  STRUCTURED,
  VERIFIED,
  REPORT_READY
}

enum ReportStatus {
  ready,
  generating,
  done
}

enum ApprovalStatus {
  draft,
  pending,
  approved,
  rejected
}

enum ApiClientStatus {
  active,
  revoked
}

@Entity
@Table(name = "organizations")
class Organization {
  @Id
  UUID id = UUID.randomUUID();

  @Column(nullable = false)
  String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  PlanType plan = PlanType.BUSINESS;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected Organization() {}

  Organization(String name, PlanType plan) {
    this.name = name;
    this.plan = plan;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "users")
class UserAccount {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false, unique = true)
  String email;

  @Column(nullable = false)
  String passwordHash;

  @Column(nullable = false)
  String role = "ROLE_ADMIN";

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected UserAccount() {}

  UserAccount(Organization organization, String email, String passwordHash) {
    this.organization = organization;
    this.email = email;
    this.passwordHash = passwordHash;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "usage_counters")
class UsageCounter {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false)
  String yearMonth;

  @Column(nullable = false)
  int reviewCount;

  @Column(nullable = false)
  int downloadCount;

  protected UsageCounter() {}

  UsageCounter(Organization organization, String yearMonth) {
    this.organization = organization;
    this.yearMonth = yearMonth;
  }
}

@Entity
@Table(name = "tenant_policies")
class TenantPolicy {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false)
  int retentionDays = 30;

  @Column(nullable = false)
  boolean requireApprovalBeforeDownload = true;

  @Column(nullable = false)
  boolean piiPreviewAllowed = false;

  @Column(nullable = false)
  boolean webhookEnabled = true;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  @Column(nullable = false)
  OffsetDateTime updatedAt;

  protected TenantPolicy() {}

  TenantPolicy(Organization organization) {
    this.organization = organization;
  }

  @PrePersist
  void onCreate() {
    OffsetDateTime now = OffsetDateTime.now();
    if (createdAt == null) createdAt = now;
    if (updatedAt == null) updatedAt = now;
  }

  @PreUpdate
  void onUpdate() {
    updatedAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "billing_accounts")
class BillingAccount {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false)
  String billingEmail;

  @Column(nullable = false)
  String billingMode = "usage_api";

  @Column(nullable = false)
  int monthlyQuota = 1000;

  @Column(nullable = false)
  int overageUnitPriceKrw = 120;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected BillingAccount() {}

  BillingAccount(Organization organization, String billingEmail) {
    this.organization = organization;
    this.billingEmail = billingEmail;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "api_clients", uniqueConstraints = @UniqueConstraint(columnNames = "key_prefix"))
class ApiClient {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false)
  String name;

  @Column(name = "key_prefix", nullable = false)
  String keyPrefix;

  @Column(nullable = false)
  String keyHash;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  ApiClientStatus status = ApiClientStatus.active;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  OffsetDateTime lastUsedAt;

  protected ApiClient() {}

  ApiClient(Organization organization, String name, String keyPrefix, String keyHash) {
    this.organization = organization;
    this.name = name;
    this.keyPrefix = keyPrefix;
    this.keyHash = keyHash;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "webhook_endpoints")
class WebhookEndpoint {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Column(nullable = false)
  String url;

  @Column(nullable = false)
  String secret;

  @Column(nullable = false)
  boolean enabled = true;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  OffsetDateTime lastTestedAt;

  String lastTestStatus;

  protected WebhookEndpoint() {}

  WebhookEndpoint(Organization organization, String url, String secret) {
    this.organization = organization;
    this.url = url;
    this.secret = secret;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "usage_events")
class UsageEvent {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String eventType;

  @Column(nullable = false)
  int quantity = 1;

  String apiRequestId;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected UsageEvent() {}

  UsageEvent(Organization organization, ReviewCase reviewCase, String eventType, int quantity, String apiRequestId) {
    this.organization = organization;
    this.reviewCase = reviewCase;
    this.eventType = eventType;
    this.quantity = quantity;
    this.apiRequestId = apiRequestId;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "rule_thresholds")
class RuleThresholdSetting {
  @Id
  @Column(name = "rule_id", nullable = false)
  String ruleId;

  @Column(name = "green_value", nullable = false)
  double green;

  @Column(name = "yellow_value", nullable = false)
  double yellow;

  @Column(name = "red_value", nullable = false)
  double red;

  @Column(nullable = false)
  String unit;

  @Column(nullable = false)
  OffsetDateTime updatedAt;

  protected RuleThresholdSetting() {}

  RuleThresholdSetting(RuleThreshold threshold) {
    this.ruleId = threshold.ruleId();
    this.green = threshold.green();
    this.yellow = threshold.yellow();
    this.red = threshold.red();
    this.unit = threshold.unit();
  }

  RuleThreshold toThreshold() {
    return new RuleThreshold(ruleId, green, yellow, red, unit);
  }

  void apply(RuleThreshold threshold) {
    this.green = threshold.green();
    this.yellow = threshold.yellow();
    this.red = threshold.red();
    this.unit = threshold.unit();
  }

  @PrePersist
  @PreUpdate
  void onSave() {
    updatedAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "review_cases")
class ReviewCase {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  ReviewStage stage = ReviewStage.UPLOADED;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  ReportStatus reportStatus = ReportStatus.ready;

  String companyName = "검토 대기";
  String representative = "미확인";
  String businessNumber = "미확인";
  String loanPurpose = "검토 메모 없음";
  String ownerName = "담당자";
  String assigneeName = "미배정";
  String approverName = "";
  String apiRequestId = "";

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  ApprovalStatus approvalStatus = ApprovalStatus.draft;

  OffsetDateTime approvedAt;

  @Column(nullable = false)
  int piiRedactionCount;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  @Column(nullable = false)
  OffsetDateTime updatedAt;

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<DocumentFile> documents = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<ValidationResult> validations = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<ChecklistItem> checklist = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<AuditEvent> auditEvents = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<Artifact> artifacts = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<Assignment> assignments = new ArrayList<>();

  @OneToMany(mappedBy = "reviewCase", cascade = CascadeType.ALL, orphanRemoval = true)
  List<Approval> approvals = new ArrayList<>();

  protected ReviewCase() {}

  ReviewCase(Organization organization) {
    this.organization = organization;
  }

  void addDocument(DocumentFile document) {
    document.reviewCase = this;
    documents.add(document);
  }

  void addValidation(ValidationResult validation) {
    validation.reviewCase = this;
    validations.add(validation);
  }

  void addChecklist(ChecklistItem item) {
    item.reviewCase = this;
    checklist.add(item);
  }

  void addAudit(String event, String actor, String detail) {
    auditEvents.add(0, new AuditEvent(this, event, actor, detail));
  }

  void addArtifact(Artifact artifact) {
    artifact.reviewCase = this;
    artifacts.add(artifact);
  }

  void addAssignment(Assignment assignment) {
    assignment.reviewCase = this;
    assignments.add(assignment);
  }

  void addApproval(Approval approval) {
    approval.reviewCase = this;
    approvals.add(approval);
  }

  @PrePersist
  void onCreate() {
    OffsetDateTime now = OffsetDateTime.now();
    if (createdAt == null) createdAt = now;
    if (updatedAt == null) updatedAt = now;
    normalizeSummaryFields();
  }

  @PreUpdate
  void onUpdate() {
    updatedAt = OffsetDateTime.now();
    normalizeSummaryFields();
  }

  private void normalizeSummaryFields() {
    companyName = compact(companyName, 120);
    representative = compact(representative, 80);
    businessNumber = compact(businessNumber, 40);
    loanPurpose = compact(loanPurpose, 200);
    ownerName = compact(ownerName, 80);
    assigneeName = compact(assigneeName, 80);
    approverName = compact(approverName, 80);
    apiRequestId = compact(apiRequestId, 80);
  }

  private String compact(String value, int maxLength) {
    if (value == null || value.isBlank()) return value;
    String cleaned = value.replaceAll("\\s+", " ").trim();
    return cleaned.length() <= maxLength ? cleaned : cleaned.substring(0, maxLength);
  }
}

@Entity
@Table(name = "review_packages")
class ReviewPackage {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String packageName;

  @Column(nullable = false)
  String status = "open";

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected ReviewPackage() {}

  ReviewPackage(Organization organization, ReviewCase reviewCase, String packageName) {
    this.organization = organization;
    this.reviewCase = reviewCase;
    this.packageName = packageName;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "assignments")
class Assignment {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String assignee;

  @Column(nullable = false)
  String status = "assigned";

  @Column(nullable = false)
  OffsetDateTime assignedAt;

  protected Assignment() {}

  Assignment(ReviewCase reviewCase, String assignee) {
    this.reviewCase = reviewCase;
    this.assignee = assignee;
  }

  @PrePersist
  void onCreate() {
    if (assignedAt == null) assignedAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "approvals")
class Approval {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String approver;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  ApprovalStatus status;

  @Column(columnDefinition = "TEXT")
  String comment;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected Approval() {}

  Approval(ReviewCase reviewCase, String approver, ApprovalStatus status, String comment) {
    this.reviewCase = reviewCase;
    this.approver = approver;
    this.status = status;
    this.comment = comment;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "immutable_audit_logs")
class ImmutableAuditLog {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "organization_id")
  Organization organization;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String event;

  @Column(nullable = false)
  String actor;

  @Column(nullable = false, columnDefinition = "TEXT")
  String detail;

  @Column(nullable = false)
  String previousHash;

  @Column(nullable = false)
  String hash;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected ImmutableAuditLog() {}

  ImmutableAuditLog(Organization organization, ReviewCase reviewCase, String event, String actor, String detail, String previousHash, String hash) {
    this.organization = organization;
    this.reviewCase = reviewCase;
    this.event = event;
    this.actor = actor;
    this.detail = detail;
    this.previousHash = previousHash;
    this.hash = hash;
  }

  @PrePersist
  void onCreate() {
    if (createdAt == null) createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "document_files")
class DocumentFile {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String documentType;

  @Column(nullable = false)
  String label;

  @Column(nullable = false)
  String fileName;

  @Column(nullable = false)
  String objectKey;

  String mimeType;

  @Column(nullable = false)
  long fileSize;

  @Column(nullable = false)
  int confidence;

  @Column(nullable = false)
  String status;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  Severity severity;

  @Column(columnDefinition = "TEXT")
  String previewText;

  @Column(nullable = false)
  boolean sourceSafe = false;

  @Column(nullable = false)
  int serverPiiDetectionCount;

  @OneToMany(mappedBy = "documentFile", cascade = CascadeType.ALL, orphanRemoval = true)
  List<ExtractedField> fields = new ArrayList<>();

  protected DocumentFile() {}

  DocumentFile(String documentType, String label, String fileName, String objectKey, String mimeType, long fileSize, int confidence, String status, Severity severity, String previewText) {
    this.documentType = documentType;
    this.label = label;
    this.fileName = fileName;
    this.objectKey = objectKey;
    this.mimeType = mimeType;
    this.fileSize = fileSize;
    this.confidence = confidence;
    this.status = status;
    this.severity = severity;
    this.previewText = previewText;
  }

  void addField(ExtractedField field) {
    field.documentFile = this;
    fields.add(field);
  }
}

@Entity
@Table(name = "extracted_fields")
class ExtractedField {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "document_file_id")
  DocumentFile documentFile;

  @Column(nullable = false)
  String label;

  @Column(name = "field_value", columnDefinition = "TEXT")
  String value;

  @Column(columnDefinition = "TEXT")
  String normalizedValue;

  @Column(columnDefinition = "TEXT")
  String editedValue;

  @Column(columnDefinition = "TEXT")
  String sourceText;

  String evidence;

  @Column(nullable = false)
  int pageNumber = 1;

  @Column(name = "bbox_x", nullable = false)
  double bboxX;

  @Column(name = "bbox_y", nullable = false)
  double bboxY;

  @Column(name = "bbox_width", nullable = false)
  double bboxWidth;

  @Column(name = "bbox_height", nullable = false)
  double bboxHeight;

  String bboxRaw;

  @Column(nullable = false)
  String bboxSource = "none";

  @Column(nullable = false)
  boolean needsHumanReview;

  @Column(nullable = false)
  int confidence;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  Severity severity;

  String editedBy;
  OffsetDateTime editedAt;

  protected ExtractedField() {}

  ExtractedField(String label, String value, String evidence, int confidence, String bboxRaw, Severity severity) {
    this.label = label;
    this.value = value;
    this.sourceText = value;
    this.evidence = evidence;
    this.confidence = confidence;
    this.bboxRaw = bboxRaw;
    this.severity = severity;
    parseBbox(bboxRaw);
    this.bboxSource = hasUsableBbox() ? "heuristic" : "none";
    this.needsHumanReview = severity != Severity.green || !hasUsableBbox();
  }

  String effectiveValue() {
    return editedValue == null || editedValue.isBlank() ? value : editedValue;
  }

  String canonicalValue() {
    String current = effectiveValue();
    if (editedValue != null && !editedValue.isBlank()) return current;
    return normalizedValue == null || normalizedValue.isBlank() ? current : normalizedValue;
  }

  void parseBbox(String raw) {
    if (raw == null) return;
    Matcher page = Pattern.compile("p\\s*\\.?\\s*(\\d+)", Pattern.CASE_INSENSITIVE).matcher(raw);
    boolean hasPagePrefix = page.find();
    if (hasPagePrefix) pageNumber = Math.max(1, (int) parseDouble(page.group(1)));

    Matcher named = Pattern.compile(
        "x\\s*[:=]?\\s*(-?\\d+(?:\\.\\d+)?).*?y\\s*[:=]?\\s*(-?\\d+(?:\\.\\d+)?).*?w\\s*[:=]?\\s*(-?\\d+(?:\\.\\d+)?).*?h\\s*[:=]?\\s*(-?\\d+(?:\\.\\d+)?)",
        Pattern.CASE_INSENSITIVE
    ).matcher(raw);
    if (named.find()) {
      bboxX = parseDouble(named.group(1));
      bboxY = parseDouble(named.group(2));
      bboxWidth = parseDouble(named.group(3));
      bboxHeight = parseDouble(named.group(4));
      return;
    }

    String normalized = raw.replaceAll("[^-0-9. ]", " ").trim().replaceAll("\\s+", " ");
    String[] parts = normalized.split(" ");
    int offset = hasPagePrefix && parts.length >= 5 ? 1 : 0;
    if (parts.length >= offset + 4) {
      bboxX = parseDouble(parts[offset]);
      bboxY = parseDouble(parts[offset + 1]);
      bboxWidth = parseDouble(parts[offset + 2]);
      bboxHeight = parseDouble(parts[offset + 3]);
    }
  }

  boolean hasUsableBbox() {
    return bboxWidth > 0 && bboxHeight > 0 && bboxRaw != null && !bboxRaw.isBlank() && !"n/a".equalsIgnoreCase(bboxRaw);
  }

  void applyBbox(String raw, String source) {
    if (raw == null || raw.isBlank()) return;
    bboxRaw = raw;
    bboxX = 0;
    bboxY = 0;
    bboxWidth = 0;
    bboxHeight = 0;
    parseBbox(raw);
    bboxSource = hasUsableBbox() ? source : "none";
    needsHumanReview = severity != Severity.green || !hasUsableBbox();
  }

  private double parseDouble(String value) {
    try {
      return Double.parseDouble(value);
    } catch (NumberFormatException ignored) {
      return 0;
    }
  }
}

@Entity
@Table(name = "validation_results")
class ValidationResult {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String ruleId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  Severity severity;

  @Column(nullable = false)
  String title;

  @Column(nullable = false, columnDefinition = "TEXT")
  String detail;

  @Column(nullable = false)
  String evidence;

  @Column(nullable = false)
  String ownerAction;

  @Column(nullable = false)
  int scoreImpact;

  protected ValidationResult() {}

  ValidationResult(String ruleId, Severity severity, String title, String detail, String evidence, String ownerAction) {
    this(ruleId, severity, title, detail, evidence, ownerAction, defaultScoreImpact(severity));
  }

  ValidationResult(String ruleId, Severity severity, String title, String detail, String evidence, String ownerAction, int scoreImpact) {
    this.ruleId = ruleId;
    this.severity = severity;
    this.title = title;
    this.detail = detail;
    this.evidence = evidence;
    this.ownerAction = ownerAction;
    this.scoreImpact = scoreImpact;
  }

  private static int defaultScoreImpact(Severity severity) {
    if (severity == Severity.red) return 100;
    if (severity == Severity.yellow) return 40;
    return 0;
  }
}

@Entity
@Table(name = "checklist_items")
class ChecklistItem {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String label;

  @Column(nullable = false)
  boolean checked;

  protected ChecklistItem() {}

  ChecklistItem(ReviewCase reviewCase, String label, boolean checked) {
    this.reviewCase = reviewCase;
    this.label = label;
    this.checked = checked;
  }
}

@Entity
@Table(name = "audit_events")
class AuditEvent {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String event;

  @Column(nullable = false)
  String actor;

  @Column(nullable = false, columnDefinition = "TEXT")
  String detail;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected AuditEvent() {}

  AuditEvent(ReviewCase reviewCase, String event, String actor, String detail) {
    this.reviewCase = reviewCase;
    this.event = event;
    this.actor = actor;
    this.detail = detail;
    this.createdAt = OffsetDateTime.now();
  }
}

@Entity
@Table(name = "artifacts")
class Artifact {
  @Id
  UUID id = UUID.randomUUID();

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "review_case_id")
  ReviewCase reviewCase;

  @Column(nullable = false)
  String artifactId;

  @Column(nullable = false)
  String fileName;

  @Column(nullable = false)
  String label;

  @Column(nullable = false)
  String mimeType;

  @Column(nullable = false)
  String objectKey;

  @Column(nullable = false)
  OffsetDateTime createdAt;

  protected Artifact() {}

  Artifact(String artifactId, String fileName, String label, String mimeType, String objectKey) {
    this.artifactId = artifactId;
    this.fileName = fileName;
    this.label = label;
    this.mimeType = mimeType;
    this.objectKey = objectKey;
    this.createdAt = OffsetDateTime.now();
  }
}
