package com.modaly.creditreview;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface OrganizationRepository extends JpaRepository<Organization, UUID> {}

interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {
  Optional<UserAccount> findByEmail(String email);
}

interface UsageCounterRepository extends JpaRepository<UsageCounter, UUID> {
  Optional<UsageCounter> findByOrganizationAndYearMonth(Organization organization, String yearMonth);
}

interface TenantPolicyRepository extends JpaRepository<TenantPolicy, UUID> {
  Optional<TenantPolicy> findByOrganization(Organization organization);
}

interface BillingAccountRepository extends JpaRepository<BillingAccount, UUID> {
  Optional<BillingAccount> findByOrganization(Organization organization);
}

interface ApiClientRepository extends JpaRepository<ApiClient, UUID> {
  Optional<ApiClient> findByKeyPrefix(String keyPrefix);
  List<ApiClient> findByOrganizationOrderByCreatedAtDesc(Organization organization);
}

interface WebhookEndpointRepository extends JpaRepository<WebhookEndpoint, UUID> {
  List<WebhookEndpoint> findByOrganizationOrderByCreatedAtDesc(Organization organization);
}

interface UsageEventRepository extends JpaRepository<UsageEvent, UUID> {
  List<UsageEvent> findByOrganizationAndCreatedAtAfter(Organization organization, OffsetDateTime createdAt);
}

interface RuleThresholdSettingRepository extends JpaRepository<RuleThresholdSetting, String> {}

interface ReviewCaseRepository extends JpaRepository<ReviewCase, UUID> {
  Optional<ReviewCase> findDetailedById(UUID id);
  Optional<ReviewCase> findDetailedByIdAndOrganization(UUID id, Organization organization);
  List<ReviewCase> findByOrganizationOrderByCreatedAtDesc(Organization organization);
}

interface DocumentFileRepository extends JpaRepository<DocumentFile, UUID> {}

interface ExtractedFieldRepository extends JpaRepository<ExtractedField, UUID> {}

interface ValidationResultRepository extends JpaRepository<ValidationResult, UUID> {}

interface ChecklistItemRepository extends JpaRepository<ChecklistItem, UUID> {}

interface ArtifactRepository extends JpaRepository<Artifact, UUID> {}

interface ReviewPackageRepository extends JpaRepository<ReviewPackage, UUID> {}

interface AssignmentRepository extends JpaRepository<Assignment, UUID> {}

interface ApprovalRepository extends JpaRepository<Approval, UUID> {}

interface ImmutableAuditLogRepository extends JpaRepository<ImmutableAuditLog, UUID> {
  Optional<ImmutableAuditLog> findTopByOrganizationOrderByCreatedAtDesc(Organization organization);
  List<ImmutableAuditLog> findByOrganizationOrderByCreatedAtDesc(Organization organization);
}
