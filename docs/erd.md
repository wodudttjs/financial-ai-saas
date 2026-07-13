# ERD

```mermaid
erDiagram
  ORGANIZATIONS ||--o{ USERS : owns
  ORGANIZATIONS ||--o{ REVIEW_CASES : owns
  ORGANIZATIONS ||--o{ USAGE_COUNTERS : tracks
  REVIEW_CASES ||--o{ DOCUMENT_FILES : contains
  REVIEW_CASES ||--o{ VALIDATION_RESULTS : produces
  REVIEW_CASES ||--o{ CHECKLIST_ITEMS : requires
  REVIEW_CASES ||--o{ AUDIT_EVENTS : records
  REVIEW_CASES ||--o{ ARTIFACTS : creates
  DOCUMENT_FILES ||--o{ EXTRACTED_FIELDS : extracts
```
