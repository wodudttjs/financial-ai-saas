ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS assignee_name VARCHAR(255) DEFAULT '미배정';
ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approver_name VARCHAR(255) DEFAULT '';
ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS api_request_id VARCHAR(128) DEFAULT '';
ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approval_status VARCHAR(32) DEFAULT 'draft' NOT NULL;
ALTER TABLE review_cases ADD COLUMN IF NOT EXISTS approved_at TIMESTAMP WITH TIME ZONE;

CREATE TABLE IF NOT EXISTS tenant_policies (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  retention_days INTEGER NOT NULL,
  require_approval_before_download BOOLEAN NOT NULL,
  pii_preview_allowed BOOLEAN NOT NULL,
  webhook_enabled BOOLEAN NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS billing_accounts (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  billing_email VARCHAR(255) NOT NULL,
  billing_mode VARCHAR(64) NOT NULL,
  monthly_quota INTEGER NOT NULL,
  overage_unit_price_krw INTEGER NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS api_clients (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  name VARCHAR(255) NOT NULL,
  key_prefix VARCHAR(64) NOT NULL UNIQUE,
  key_hash VARCHAR(255) NOT NULL,
  status VARCHAR(32) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  last_used_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS webhook_endpoints (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  url VARCHAR(1024) NOT NULL,
  secret VARCHAR(255) NOT NULL,
  enabled BOOLEAN NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  last_tested_at TIMESTAMP WITH TIME ZONE,
  last_test_status VARCHAR(255)
);

CREATE TABLE IF NOT EXISTS usage_events (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  review_case_id UUID REFERENCES review_cases(id) ON DELETE SET NULL,
  event_type VARCHAR(128) NOT NULL,
  quantity INTEGER NOT NULL,
  api_request_id VARCHAR(128),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS review_packages (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  package_name VARCHAR(255) NOT NULL,
  status VARCHAR(64) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS assignments (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  assignee VARCHAR(255) NOT NULL,
  status VARCHAR(64) NOT NULL,
  assigned_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS approvals (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  approver VARCHAR(255) NOT NULL,
  status VARCHAR(32) NOT NULL,
  comment TEXT,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS immutable_audit_logs (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  review_case_id UUID REFERENCES review_cases(id) ON DELETE SET NULL,
  event VARCHAR(128) NOT NULL,
  actor VARCHAR(255) NOT NULL,
  detail TEXT NOT NULL,
  previous_hash VARCHAR(128) NOT NULL,
  hash VARCHAR(128) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_review_cases_org_created ON review_cases(organization_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_usage_events_org_created ON usage_events(organization_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_immutable_audit_logs_org_created ON immutable_audit_logs(organization_id, created_at DESC);
