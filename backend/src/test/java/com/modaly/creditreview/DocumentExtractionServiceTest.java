package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class DocumentExtractionServiceTest {
  private final PiiDetectionService piiDetection = new PiiDetectionService();
  private final DocumentExtractionService service = new DocumentExtractionService(
      (bytes, fileName, mimeType) -> "",
      (documentType, rawText, reviewPrompt) -> List.of(),
      new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
      new ObjectMapper(),
      new NormalizationService(),
      piiDetection
  );

  @Test
  void extractsTextFromTextPdfWithPdfBox() throws Exception {
    byte[] pdf = textPdf("Business License 123-45-67890");

    String text = service.extractText("business_license.pdf", "application/pdf", pdf);

    assertThat(text).contains("Business License", "123-45-67890");
  }

  @Test
  void mapsKnownBusinessLicenseFieldsFromImageOcr() {
    String text = """
        상호: 주식회사 미래테크
        대표자명: 김철수
        사업자번호: 123-45-67890
        사업장: 서울시 강남구 테헤란로 142
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> text,
        (documentType, rawText, reviewPrompt) -> List.of(),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("business_license.png", "case/file.png", "image/png", text.length(), text.getBytes(StandardCharsets.UTF_8));

    assertThat(document.documentType).isEqualTo("사업자등록증");
    assertThat(document.fields).extracting(field -> field.label).contains("상호", "대표자명", "사업자번호", "사업장 주소");
    assertThat(document.fields).filteredOn(field -> field.label.equals("사업자번호")).first()
        .extracting(ExtractedField::effectiveValue)
        .isEqualTo("123-45-67890");
  }

  @Test
  void mapsGovernmentLocalTaxCertificateFieldsFromOcrText() {
    String text = """
        지방세 납세증명(신청)서
        성명(법인명)
        Resident Name(Corporation Name)
        홍길동
        주민(법인,외국인)등록번호
        760101-1234567
        주소(영업소)
        경상남도 통영시 중앙로 1
        접수일시 2026-05-01 14:58:33
        해당 사항 없음(None)
        1. 증명서 유효기간 : 2026년(Year) 05월(Month) 31일(Day)
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> text,
        (documentType, rawText, reviewPrompt) -> List.of(),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("local_tax.pdf", "case/local_tax.pdf", "application/pdf", text.length(), text.getBytes(StandardCharsets.UTF_8));

    assertThat(document.documentType).isEqualTo("지방세 납세증명서");
    assertThat(value(document, "납세자명")).isEqualTo("홍길동");
    assertThat(value(document, "등록번호")).isEqualTo("760101-*******");
    assertThat(value(document, "발급일")).isEqualTo("2026-05-01");
    assertThat(value(document, "유효기간")).isEqualTo("2026-05-31");
    assertThat(value(document, "체납 여부")).isEqualTo("체납 없음");
  }

  @Test
  void masksSensitiveTextBeforeStructuringPreviewAndFieldResponse() {
    String text = """
        Local Tax Payment Certificate
        Business number 101-11-10073
        Resident registration number 900101-1234567
        Phone 010-1234-5678
        Account 110-123-123456
        """;
    AtomicReference<String> structuredText = new AtomicReference<>("");
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> text,
        (documentType, rawText, reviewPrompt) -> {
          structuredText.set(rawText);
          return List.of(
              new ExtractedField("resident_registration_number", "900101-1234567", "OpenAI structured output", 98, "n/a", Severity.green),
              new ExtractedField("phone_number", "010-1234-5678", "OpenAI structured output", 98, "n/a", Severity.green),
              new ExtractedField("account_number", "110-123-123456", "OpenAI structured output", 98, "n/a", Severity.green),
              new ExtractedField("business_number", "101-11-10073", "OpenAI structured output", 98, "n/a", Severity.green)
          );
        },
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("local_tax.txt", "case/local_tax.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "local tax", "");

    assertThat(document.sourceSafe).isFalse();
    assertThat(document.serverPiiDetectionCount).isEqualTo(3);
    assertThat(structuredText.get())
        .doesNotContain("900101-1234567", "010-1234-5678", "110-123-123456")
        .contains("900101-*******", "010-****-5678", "110-****-****", "101-11-10073");
    assertThat(document.previewText).doesNotContain("900101-1234567", "010-1234-5678", "110-123-123456");
    assertThat(document.fields).extracting(ExtractedField::effectiveValue)
        .doesNotContain("900101-1234567", "010-1234-5678", "110-123-123456")
        .contains("900101-*******", "010-****-5678", "110-****-****", "101-11-10073");
  }

  @Test
  void allowsSourcePreviewOnlyWhenExtractedTextHasNoSensitiveValues() {
    String text = """
        Business Registration
        Business number: 101-11-10073
        Issue date: 2026-02-02
        Representative: Lee Seoyeon
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> text,
        (documentType, rawText, reviewPrompt) -> List.of(),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("business_registration.txt", "case/business_registration.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "business registration", "");

    assertThat(document.sourceSafe).isTrue();
    assertThat(document.serverPiiDetectionCount).isZero();
  }

  @Test
  void parsesNamedBboxWithoutUsingPageNumberAsCoordinate() {
    ExtractedField field = new ExtractedField("유효기간", "2026-05-31", "test", 94, "[p.2 x120.5 y240.25 w80 h18]", Severity.green);

    assertThat(field.pageNumber).isEqualTo(2);
    assertThat(field.bboxX).isEqualTo(120.5);
    assertThat(field.bboxY).isEqualTo(240.25);
    assertThat(field.bboxWidth).isEqualTo(80);
    assertThat(field.bboxHeight).isEqualTo(18);
  }

  @Test
  void deterministicDatasetExtractionMapsEnglishBusinessRegistrationWithoutAiStructuring() {
    DocumentExtractionService deterministic = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> "",
        (documentType, rawText, reviewPrompt) -> {
          throw new AssertionError("dataset evaluation should not call OpenAI structuring");
        },
        new AiProperties("test-key", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );
    String text = """
        BUSINESS REGISTRATION
        Company: Modaly Sample 001 Co Ltd
        Representative: Lee Seoyeon
        Business number: 101-11-10073
        Business address: Busan Digital-ro 101
        Issue date: 2026-02-02
        """;

    DocumentFile document = deterministic.analyzeDeterministic("business_registration.txt", "dataset/001/business_registration.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "사업자등록증", "dataset evaluation");

    assertThat(document.documentType).isEqualTo("사업자등록증");
    assertThat(value(document, "Business number")).isEqualTo("101-11-10073");
    assertThat(value(document, "Representative")).isEqualTo("Lee Seoyeon");
  }

  @Test
  void enrichesStructuredFieldsWithMatchingOcrLineBbox() {
    String text = """
        [p.1 x10 y20 w140 h14] Business number: 101-11-10073
        [p.1 x10 y40 w160 h14] Representative: Lee Seoyeon
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> "",
        (documentType, rawText, reviewPrompt) -> List.of(new ExtractedField("Business number", "101-11-10073", "OpenAI structured output", 94, "n/a", Severity.green)),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("business_registration.txt", "case/business_registration.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "사업자등록증", "");

    ExtractedField field = document.fields.get(0);
    assertThat(field.bboxSource).isEqualTo("upstage");
    assertThat(field.bboxX).isEqualTo(10);
    assertThat(field.bboxY).isEqualTo(20);
    assertThat(field.needsHumanReview).isFalse();
  }

  @Test
  void doesNotAttachBboxWhenStructuredValueDoesNotMatchOcrLine() {
    String text = """
        [p.1 x10 y20 w140 h14] Business number: 101-11-10073
        [p.1 x10 y40 w160 h14] Representative: Lee Seoyeon
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> "",
        (documentType, rawText, reviewPrompt) -> List.of(new ExtractedField("Business number", "999-99-99999", "OpenAI structured output", 94, "n/a", Severity.green)),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("business_registration.txt", "case/business_registration.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "business_registration", "");

    ExtractedField field = document.fields.get(0);
    assertThat(field.hasUsableBbox()).isFalse();
    assertThat(field.bboxSource).isEqualTo("none");
    assertThat(field.needsHumanReview).isTrue();
  }

  @Test
  void enrichesFormattedDateBboxWhenAllValueTokensMatchOcrLine() {
    String text = """
        [p.1 x30 y80 w220 h14] Valid until 2026 Year 05 Month 31 Day
        [p.1 x30 y100 w180 h14] Issue date 2026 Year 05 Month 01 Day
        """;
    DocumentExtractionService ocrService = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> "",
        (documentType, rawText, reviewPrompt) -> List.of(new ExtractedField("Valid until", "2026-05-31", "OpenAI structured output", 94, "n/a", Severity.green)),
        new AiProperties("", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        new NormalizationService(),
        piiDetection
    );

    DocumentFile document = ocrService.analyze("local_tax.txt", "case/local_tax.txt", "text/plain", text.length(), text.getBytes(StandardCharsets.UTF_8), "local-tax", "");

    ExtractedField field = document.fields.get(0);
    assertThat(field.bboxSource).isEqualTo("upstage");
    assertThat(field.bboxX).isEqualTo(30);
    assertThat(field.bboxY).isEqualTo(80);
    assertThat(field.needsHumanReview).isFalse();
  }

  private String value(DocumentFile document, String label) {
    return document.fields.stream().filter(field -> field.label.equals(label)).findFirst().orElseThrow().effectiveValue();
  }

  private byte[] textPdf(String text) throws Exception {
    try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      PDPage page = new PDPage();
      document.addPage(page);
      try (PDPageContentStream content = new PDPageContentStream(document, page)) {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        content.newLineAtOffset(72, 720);
        content.showText(text);
        content.endText();
      }
      document.save(output);
      return output.toByteArray();
    }
  }
}
