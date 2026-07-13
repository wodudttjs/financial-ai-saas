package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ReportServiceTest {
  @Test
  void generatedArtifactsIncludeDisclaimerAndAuditLog() throws Exception {
    Path root = Path.of("target/test-storage", UUID.randomUUID().toString());
    LocalObjectStorageService storage = new LocalObjectStorageService(new StorageProperties("local", root.toString(), "", "", "", "modaly"));
    ReportNarrativeService narrative = new ReportNarrativeService(new AiProperties("", "gpt-5.4-mini", "", "", "", "", ""), new ObjectMapper());
    ReportService service = new ReportService(storage, narrative);
    ReviewCase review = reviewCase();

    var artifacts = service.generate(review);

    assertThat(artifacts).extracting(artifact -> artifact.artifactId).containsExactly("word", "excel", "checklist");
    assertThat(wordText(storage.get(artifact(artifacts, "word").objectKey))).contains(ReportService.DISCLAIMER, "보고서 요약", "AI는 최종 판단자", "감사 로그");
    assertThat(excelText(storage.get(artifact(artifacts, "excel").objectKey))).contains(ReportService.DISCLAIMER);
    assertThat(pdfText(storage.get(artifact(artifacts, "checklist").objectKey))).contains("담당자 체크리스트", "보고서 요약", "AI는 최종 판단자", "감사 로그");
  }

  private ReviewCase reviewCase() {
    ReviewCase review = new ReviewCase(new Organization("Test Org", PlanType.BUSINESS));
    review.companyName = "주식회사 미래테크";
    review.representative = "김철수";
    review.businessNumber = "123-45-67890";
    review.addValidation(new ValidationResult("business-number", Severity.red, "사업자번호 정합성 불일치", "부가세 증명과 다릅니다.", "p.1", "원문 대조"));
    review.addChecklist(new ChecklistItem(review, "빨강 항목 재확인 완료", false));
    review.addAudit("보고서 생성", "담당자", "테스트 감사 로그");
    return review;
  }

  private Artifact artifact(Iterable<Artifact> artifacts, String id) {
    for (Artifact artifact : artifacts) {
      if (artifact.artifactId.equals(id)) return artifact;
    }
    throw new IllegalArgumentException(id);
  }

  private String wordText(byte[] bytes) throws Exception {
    try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
      StringBuilder builder = new StringBuilder();
      document.getParagraphs().forEach(paragraph -> builder.append(paragraph.getText()).append('\n'));
      return builder.toString();
    }
  }

  private String excelText(byte[] bytes) throws Exception {
    try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      return workbook.getSheet("검증 결과").getRow(1).getCell(4).getStringCellValue();
    }
  }

  private String pdfText(byte[] bytes) throws Exception {
    try (var document = Loader.loadPDF(bytes)) {
      return new PDFTextStripper().getText(document);
    }
  }
}
