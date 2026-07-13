# DATA_SCHEMA.md — 데이터 스키마 정의

OCR, 구조화, 룰 엔진, 데이터셋 단계에서 사용하는 JSON 스키마를 정의한다. 에이전트는 새 API/모델을 만들 때 이 스키마와 필드명을 그대로 재사용한다.

---

## 1. OCR 결과 스키마 (Upstage 등 Document AI 출력)

```json
{
  "document_type": "사업자등록증",
  "raw_text": "...",
  "fields": [
    {
      "name": "대표자명",
      "value": "홍길동",
      "confidence": 0.97,
      "page": 1,
      "bbox": [120, 240, 310, 270]
    }
  ]
}
```

### 필드별 의미

| 항목 | 의미 |
|---|---|
| `document_type` | 문서 유형 |
| `field_name` | 필드명 |
| `value` | 추출값 |
| `confidence` | OCR 신뢰도 |
| `page` | 원문 페이지 |
| `bbox` | 원문 좌표 (bounding box) |
| `raw_text` | 원문 OCR 텍스트 |
| `source_file_id` | 원본 파일 ID |

이 정보들이 있어야 스플릿 뷰에서 "왜 이 값을 뽑았는지"를 원문과 대조해서 보여줄 수 있다. `bbox`, `confidence`, `source_file_id`는 절대 생략하지 않는다.

---

## 2. LLM에게 전달할 입력 (구조화 요청)

원본 이미지 대신 OCR 텍스트 + 후보 필드만 전달하는 것을 기본으로 한다.

```json
{
  "document_type": "국세 납세증명서",
  "ocr_text": "...",
  "candidate_fields": {
    "납세자명": "홍길동",
    "사업자번호": "123-45-67890",
    "발급일": "2026-07-01",
    "유효기간": "2026-07-31"
  }
}
```

지시 프롬프트 필수 요소 (`AGENT.md` 원칙 3 참고):
- 아래 JSON Schema에 맞게 정리할 것
- 모르는 값은 추측하지 말고 null로 둘 것
- 원문에 없는 값은 만들지 말 것
- 날짜는 `YYYY-MM-DD`로 정규화할 것
- 사업자번호는 숫자만 남길 것

---

## 3. 구조화 결과 스키마 (OpenAI Structured Output)

```json
{
  "business_registration": {
    "company_name": "모달리",
    "representative_name": "홍길동",
    "business_number": "1234567890",
    "address": "부산광역시 ...",
    "business_type": "서비스업",
    "business_item": "소프트웨어 개발"
  }
}
```

반드시 OpenAI Structured Outputs(모델 응답이 JSON Schema를 따르도록 강제하는 기능)를 사용한다. 자유 문장 출력 방식은 사용하지 않는다.

---

## 4. 룰 엔진 출력 스키마

```json
{
  "overall_status": "YELLOW",
  "issues": [
    {
      "rule": "ADDRESS_SIMILARITY_LOW",
      "status": "YELLOW",
      "message": "사업자등록증 주소와 임대차계약서 소재지가 일부 다릅니다.",
      "evidence": ["business_license.address", "lease_contract.location"]
    }
  ]
}
```

`overall_status`, `issues[].rule`, `issues[].status`, `issues[].evidence`는 필수 필드. `message`는 코드가 생성한 1차 문구이며, 이후 LLM이 이를 다듬어 최종 설명 문장을 만든다.

---

## 5. 학습/평가용 Ground Truth 스키마 (데이터셋 구축용)

```json
{
  "대표자명": "홍길동",
  "사업자번호": "1234567890",
  "주소": "부산광역시 ..."
}
```

문서 세트 폴더 구조:

```
dataset/
├── 001/
│   ├── 사업자등록증.pdf
│   ├── 국세.pdf
│   ├── 지방세.pdf
│   ├── 임대차계약서.pdf
│   ├── 재무제표.pdf
│   └── ground_truth.json
├── 002/
│   └── ...
```

이 ground truth는 OCR 정확도 자동 채점(예: "홍길동"을 "홍 길 동"으로 오독했는지) 및 향후 파인튜닝 데이터 생성의 기준이 된다.

---

## 6. 파인튜닝용 데이터 형식 (조건부, 최후 단계에서만 사용)

```json
{
  "messages": [
    {
      "role": "user",
      "content": "OCR Text..."
    },
    {
      "role": "assistant",
      "content": "JSON 결과"
    }
  ]
}
```

- Input: OCR 원문 텍스트
- Output: 정답 JSON (Ground Truth 기반)
- 최소 1,000~3,000건 이상 확보 전에는 사용하지 않는다. (`ROADMAP.md` Phase 7 참조)
