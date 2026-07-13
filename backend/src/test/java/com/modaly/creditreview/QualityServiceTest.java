package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class QualityServiceTest {
  private final RuleEngineService rules = new RuleEngineService();
  private final QualityService quality = new QualityService();

  @Test
  void singleDocumentModeScoresOnlyApplicableRulesAndStillReportsMissingPackageDocuments() {
    ReviewCase review = new ReviewCase(new Organization("Dataset", PlanType.BUSINESS));
    DocumentFile localTax = doc(
        "local-tax",
        field("Taxpayer", "Lee Seoyeon"),
        field("Issue date", LocalDate.now().toString()),
        field("Valid until", "2099-12-31"),
        field("Arrears", "none")
    );
    review.addDocument(localTax);
    rules.evaluate(List.of(localTax)).forEach(review::addValidation);

    QualityResponse response = quality.assess(review);

    assertThat(response.mode()).isEqualTo("single_document");
    assertThat(response.missingDocuments()).hasSize(5);
    assertThat(response.ruleScore()).isEqualTo(100);
    assertThat(response.overallScore()).isGreaterThanOrEqualTo(95);
    assertThat(response.blockingRules()).isEmpty();
    assertThat(response.metrics())
        .filteredOn(metric -> metric.label().equals("Rule score"))
        .first()
        .extracting(QualityMetricResponse::detail)
        .asString()
        .contains("package-missing rules excluded");
  }

  private DocumentFile doc(String type, ExtractedField... fields) {
    DocumentFile document = new DocumentFile(type, type, type + ".txt", "test/" + type, "text/plain", 0, 95, "complete", Severity.green, "");
    for (ExtractedField field : fields) document.addField(field);
    return document;
  }

  private ExtractedField field(String label, String value) {
    return new ExtractedField(label, value, "test", 95, "x1 y1 w1 h1", Severity.green);
  }
}
