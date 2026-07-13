package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ReviewFlowIntegrationTest {
  @Autowired ReviewService reviews;
  @Autowired DocumentFileRepository documentFiles;
  @Autowired ObjectStorageService storage;

  @Test
  void uploadedReviewCanGenerateReportsAndBeFetched() throws Exception {
    MockMultipartFile file = new MockMultipartFile("files", "business_license.pdf", "application/pdf", blankPdf());
    ReviewResponse created = reviews.createFromUpload(List.of(file), 0, "테스트 검토 메모", List.of("사업자등록증"));

    assertThat(created.stage()).isEqualTo("MASKED");
    UUID id = created.id();
    ReviewResponse analyzed = waitUntil(id, review -> "VERIFIED".equals(review.stage()));

    assertThat(analyzed.rules()).hasSize(16);
    assertThat(analyzed.rules()).extracting(RuleResponse::id).contains("national-tax-arrears", "local-tax-arrears", "lease-expiry", "recent-issue", "required-documents", "human-approval");
    assertThat(analyzed.documents()).isNotEmpty();
    assertThat(analyzed.documents().getFirst().fields()).isNotEmpty();
    assertThat(analyzed.documents().getFirst().sourceAvailable()).isFalse();
    assertThat(analyzed.documents().getFirst().sourceUrl()).isNull();
    assertThat(analyzed.documents().getFirst().sourceUnavailableReason()).contains("PII");
    assertThatThrownBy(() -> reviews.downloadDocumentSource(id, analyzed.documents().getFirst().id()))
        .isInstanceOf(SecurityException.class)
        .hasMessageContaining("PII");
    DocumentFile persistedDocument = documentFiles.findById(analyzed.documents().getFirst().id()).orElseThrow();
    assertThat(persistedDocument.sourceSafe).isFalse();
    assertThatThrownBy(() -> storage.get(persistedDocument.objectKey))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("파일");
    assertThat(analyzed.auditEvents()).anySatisfy(event -> assertThat(event.event()).isEqualTo("원본 삭제"));

    UUID fieldId = analyzed.documents().getFirst().fields().getFirst().id();
    ReviewResponse updated = reviews.updateField(id, fieldId, "Corrected field value");
    FieldResponse updatedField = updated.documents().stream()
        .flatMap(document -> document.fields().stream())
        .filter(field -> field.id().equals(fieldId))
        .findFirst()
        .orElseThrow();
    assertThat(updatedField.value()).isEqualTo("Corrected field value");
    assertThat(updatedField.confidence()).isEqualTo(100);
    assertThat(updated.rules()).hasSize(16);

    ReviewResponse requested = reviews.generateReports(id);
    assertThat(requested.reportStatus()).isEqualTo("generating");
    ReviewResponse reported = waitUntil(id, review -> "done".equals(review.reportStatus()));

    assertThat(reported.stage()).isEqualTo("REPORT_READY");
    assertThat(reported.artifacts()).hasSize(3);
    assertThat(reviews.get(id).auditEvents()).isNotEmpty();
  }

  private ReviewResponse waitUntil(UUID id, Predicate<ReviewResponse> done) throws Exception {
    ReviewResponse current = reviews.get(id);
    for (int attempt = 0; attempt < 60; attempt++) {
      if (done.test(current)) return current;
      Thread.sleep(500);
      current = reviews.get(id);
    }
    return current;
  }

  private byte[] blankPdf() throws Exception {
    try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      document.addPage(new PDPage());
      document.save(output);
      return output.toByteArray();
    }
  }
}
