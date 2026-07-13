# 금융 AI SaaS

금융 문서 검토 자동화 SaaS 프로토타입입니다. 사업자등록증, 국세/지방세 납세증명서, 임대차계약서, 재무제표 등 여신 사전검토에 필요한 문서를 업로드하면 OCR로 판독하고, OpenAI Structured Output으로 필드를 정리한 뒤, Java 기반 룰 엔진으로 문서 간 정합성을 검증합니다.

> AI는 최종 판단자가 아니라 담당자 검토를 돕는 보조 도구입니다. 최종 검증, 승인, 보고서 사용 여부는 담당자가 확인해야 합니다.

## 핵심 가치

- 금융 서류 패키지 단위 업로드와 검토 흐름 제공
- OCR 원문 좌표 기반 스플릿 뷰 검증
- LLM이 아닌 결정론적 Java 룰 엔진으로 최종 검증
- `OCR 40% + Rule 60%` 기준의 신뢰도 점수 산정
- 담당자 수정 이력, 승인, 감사 로그 기반 보고서 생성
- Word, Excel, PDF 보고서 초안 생성

## 기존 금융 AI SaaS와의 차별점

| 구분 | 일반 AI 문서 요약형 서비스 | 금융 AI SaaS |
| --- | --- | --- |
| 최종 판단 | LLM이 위험도/정상 여부를 추정 | Java 룰 엔진이 정합성, 만료일, 재무 기준을 결정론적으로 판정 |
| 원문 근거 | 텍스트 추출 결과 중심 | PDF/이미지 원본 위에 bbox 초록/빨강 근거 표시 |
| 보안 흐름 | 원본 업로드 후 후처리 | 브라우저 PII 마스킹, 서버 PII 탐지, 로컬/객체 저장소 분리 |
| 운영 대상 | 단순 문서 요약 | 검토함, OCR 검증, 룰 검증, 체크리스트, 보고서, 감사 로그 |
| 책임 구조 | AI 결과를 바로 소비 | 담당자 확인/승인 후 산출물 다운로드 |

## 기술 스택

### Frontend

- React
- TypeScript
- Vite
- Lucide React
- PDF.js / pdf-lib 기반 문서 미리보기 및 브라우저 마스킹

### Backend

- Java
- Spring Boot
- Spring Security
- Spring Data JPA
- Flyway
- PostgreSQL
- Redis
- RabbitMQ
- MinIO 또는 AWS S3

### AI / OCR

- Upstage OCR: 문서 판독, 텍스트/좌표/confidence 추출
- OpenAI API: OCR 텍스트를 정해진 JSON Schema로 구조화하고 보고서 문장화
- 룰 엔진: 최종 비교, 계산, 만료일 판정, 신호등 등급 산정

## 처리 파이프라인

```text
문서 업로드
→ 브라우저 PII 마스킹
→ Upstage OCR 판독
→ OpenAI Structured Output 필드 구조화
→ 코드 정규화
→ Java Rule Engine 검증
→ 신뢰도 점수 산정
→ 담당자 확인/승인
→ Word/Excel/PDF 보고서 초안 생성
```

## 주요 화면

- 홈: 제품 소개, 실제 사용 흐름 애니메이션, 차별화 카드
- 새 검토: PDF/이미지 업로드, 문서 유형 지정, 검토 메모 입력
- 검토함: 케이스 검색, 상태, 담당자, 위험도 관리
- OCR 검증: 원문 스플릿 뷰, bbox 표시, 추출값/수정값 확인
- 룰 검증: GREEN/YELLOW/RED 룰 결과와 담당자 조치 큐
- 체크리스트: 담당자 확인 항목 관리
- 보고서: 승인 후 산출물 생성/다운로드
- 감사 로그: 업로드, 수정, 승인, 다운로드 이력 추적
- API/웹훅: 외부 연동용 API 키와 사용량 관리 화면

## 로컬 실행

### 1. 환경 변수 준비

```bash
cp .env.example .env
```

`.env`에는 실제 API 키와 비밀번호를 넣습니다. `.env`는 Git에 올리지 않습니다.

필수/주요 값:

- `OPENAI_API_KEY`
- `OPENAI_MODEL`
- `OCR_PROVIDER`
- `UPSTAGE_API_KEY`
- `UPSTAGE_OCR_URL`
- `POSTGRES_PASSWORD`
- `RABBITMQ_PASSWORD`
- `MINIO_SECRET_KEY`
- `JWT_SECRET`
- `VITE_API_BASE_URL`

### 2. 인프라 실행

```bash
npm run dev:infra
```

### 3. 백엔드 실행

```bash
npm run dev:api
```

### 4. 프론트엔드 실행

```bash
npm run dev
```

기본 접속 주소:

```text
http://127.0.0.1:5175/
```

## 테스트 및 빌드

```bash
npm run build
npm run test:api
```

데이터셋 PDF 생성:

```bash
npm run dataset:pdf
```

## 보안 및 업로드 제외 정책

다음 파일은 GitHub에 올리지 않습니다.

- `.env`, `.env.*`
- `node_modules/`
- `dist/`
- `backend/target/`
- `server/storage/`
- `backend/storage/`
- `backend/backend/storage/`
- `backend/data/`
- 로컬 DB, 로그, 업로드 원본, 생성 보고서

실제 개인정보가 포함된 문서는 저장소에 포함하면 안 됩니다. 샘플 데이터는 비식별/가짜 데이터만 사용해야 합니다.

## 문서

- `ARCHITECTURE.md`: 전체 아키텍처와 처리 흐름
- `DATA_SCHEMA.md`: OCR/구조화 필드 스키마
- `RULES_ENGINE.md`: 검증 룰 엔진 스펙
- `ROADMAP.md`: 단계별 개발 로드맵
- `AGENTS.md`: 개발 에이전트 작업 원칙

## 현재 상태

이 프로젝트는 공개형 SaaS 완전품을 목표로 하는 실무형 MVP 단계입니다. 업로드, OCR, 구조화, 룰 엔진, 품질 점수, 보고서, 감사 로그, 홈 UI/UX의 골격이 구현되어 있으며, 다음 단계는 평가 루프 고도화와 bbox 근거 표시 안정화입니다.
