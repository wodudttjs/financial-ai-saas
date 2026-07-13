CREATE TABLE organizations (
  id UUID PRIMARY KEY,
  name VARCHAR(255) NOT NULL,
  plan VARCHAR(32) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE users (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  email VARCHAR(255) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  role VARCHAR(64) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE usage_counters (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  year_month VARCHAR(7) NOT NULL,
  review_count INTEGER NOT NULL,
  download_count INTEGER NOT NULL
);

CREATE TABLE review_cases (
  id UUID PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations(id),
  stage VARCHAR(64) NOT NULL,
  report_status VARCHAR(32) NOT NULL,
  company_name VARCHAR(255),
  representative VARCHAR(255),
  business_number VARCHAR(64),
  loan_purpose VARCHAR(255),
  owner_name VARCHAR(255),
  pii_redaction_count INTEGER NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE document_files (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  document_type VARCHAR(128) NOT NULL,
  label VARCHAR(128) NOT NULL,
  file_name VARCHAR(512) NOT NULL,
  object_key VARCHAR(1024) NOT NULL,
  mime_type VARCHAR(255),
  file_size BIGINT NOT NULL,
  confidence INTEGER NOT NULL,
  status VARCHAR(64) NOT NULL,
  severity VARCHAR(16) NOT NULL,
  preview_text TEXT
);

CREATE TABLE extracted_fields (
  id UUID PRIMARY KEY,
  document_file_id UUID NOT NULL REFERENCES document_files(id) ON DELETE CASCADE,
  label VARCHAR(128) NOT NULL,
  field_value TEXT,
  edited_value TEXT,
  source_text TEXT,
  evidence VARCHAR(255),
  page_number INTEGER NOT NULL,
  bbox_x DOUBLE PRECISION NOT NULL,
  bbox_y DOUBLE PRECISION NOT NULL,
  bbox_width DOUBLE PRECISION NOT NULL,
  bbox_height DOUBLE PRECISION NOT NULL,
  bbox_raw VARCHAR(128),
  confidence INTEGER NOT NULL,
  severity VARCHAR(16) NOT NULL,
  edited_by VARCHAR(255),
  edited_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE validation_results (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  rule_id VARCHAR(128) NOT NULL,
  severity VARCHAR(16) NOT NULL,
  title VARCHAR(255) NOT NULL,
  detail TEXT NOT NULL,
  evidence VARCHAR(255) NOT NULL,
  owner_action VARCHAR(255) NOT NULL
);

CREATE TABLE checklist_items (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  label VARCHAR(255) NOT NULL,
  checked BOOLEAN NOT NULL
);

CREATE TABLE audit_events (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  event VARCHAR(128) NOT NULL,
  actor VARCHAR(255) NOT NULL,
  detail TEXT NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE artifacts (
  id UUID PRIMARY KEY,
  review_case_id UUID NOT NULL REFERENCES review_cases(id) ON DELETE CASCADE,
  artifact_id VARCHAR(64) NOT NULL,
  file_name VARCHAR(512) NOT NULL,
  label VARCHAR(255) NOT NULL,
  mime_type VARCHAR(255) NOT NULL,
  object_key VARCHAR(1024) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
