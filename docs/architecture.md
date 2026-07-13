# Modaly Credit Review Architecture

## Runtime

- Frontend: React + TypeScript + Vite.
- Backend: Java 25, Spring Boot 4.1, Spring Security, Spring Data JPA.
- Database: PostgreSQL with Flyway migrations.
- Cache/status: Redis.
- Queue contracts: RabbitMQ queues `review.analysis` and `report.generation`.
- Object storage: MinIO in Docker, local filesystem fallback for tests and single-process development.
- AI/OCR: provider keys are injected from `.env`; OCR is abstracted behind `OcrClient`, and OpenAI Responses API is scoped to field normalization support.

## Flow

1. Browser masks detectable PII before upload and sends `redactionCount`.
2. `POST /api/reviews` stores only the received masked payload.
3. PDF text is extracted with PDFBox first; images/scans are sent to the configured OCR provider.
4. Extracted fields are stored with page, bbox, confidence, source text, and edit history.
5. Deterministic validation rules produce green/yellow/red review results.
6. Word, Excel, and PDF artifacts include the mandatory AI-draft disclaimer and audit log.
7. Retention cleanup removes expired review objects according to `DATA_RETENTION_DAYS`.
