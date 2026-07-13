package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RuleEngineServiceTest {
  private final RuleEngineService service = new RuleEngineService();

  @Test
  void exposesRuleRegistryWithStableCoreRuleIds() {
    assertThat(service.registeredRuleIds()).containsExactly(
        "business-number",
        "representative",
        "address",
        "national-tax",
        "local-tax",
        "national-tax-arrears",
        "local-tax-arrears",
        "revenue",
        "debt",
        "lease-expiry",
        "recent-issue",
        "required-documents",
        "ocr-confidence",
        "capital-impairment",
        "issuer-verification",
        "human-approval"
    );
  }

  @Test
  void evaluatesCoreCreditReviewRules() {
    List<DocumentFile> documents = List.of(
        doc("business-registration", field("Representative", "Kim Cheolsu"), field("Business number", "123-45-67890"), field("Business address", "Seoul Gangnam Teheran-ro 142")),
        doc("vat-certificate", field("Business number", "123-45-67880")),
        doc("national-tax", field("Taxpayer", "Kim Cheolsu"), field("Valid until", "2099-12-31"), field("Arrears", "none")),
        doc("local-tax", field("Taxpayer", "Kim Cheolsu"), field("Valid until", "2000-01-01"), field("Arrears", "none")),
        doc("lease-contract", field("Premises address", "Seoul Gangnam Teheranro 142")),
        doc("financial-statement", field("Revenue change", "-31.6%"), field("Debt ratio", "214%"))
    );

    List<ValidationResult> results = service.evaluate(documents);

    assertThat(results).hasSize(16);
    assertThat(rule(results, "business-number").severity).isEqualTo(Severity.red);
    assertThat(rule(results, "representative").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "local-tax").severity).isEqualTo(Severity.red);
    assertThat(rule(results, "local-tax-arrears").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "revenue").severity).isEqualTo(Severity.yellow);
    assertThat(rule(results, "debt").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "lease-expiry").severity).isEqualTo(Severity.yellow);
    assertThat(rule(results, "recent-issue").severity).isEqualTo(Severity.red);
    assertThat(rule(results, "required-documents").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "ocr-confidence").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "human-approval").severity).isEqualTo(Severity.yellow);
  }

  @Test
  void evaluatesSingleLocalTaxDocumentWithoutTreatingItAsNationalTax() {
    List<DocumentFile> documents = List.of(
        doc("local-tax", field("Taxpayer", "Lee Seoyeon"), field("Issue date", "2026-07-01"), field("Valid until", "2099-12-31"), field("Arrears", "none"))
    );

    List<ValidationResult> results = service.evaluate(documents);

    assertThat(rule(results, "local-tax").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "local-tax-arrears").severity).isEqualTo(Severity.green);
    assertThat(rule(results, "national-tax").severity).isEqualTo(Severity.yellow);
    assertThat(rule(results, "national-tax-arrears").severity).isEqualTo(Severity.yellow);
  }

  private ValidationResult rule(List<ValidationResult> results, String id) {
    return results.stream().filter(result -> result.ruleId.equals(id)).findFirst().orElseThrow();
  }

  private DocumentFile doc(String type, ExtractedField... fields) {
    DocumentFile document = new DocumentFile(type, type, type + ".txt", "test/" + type, "text/plain", 0, 90, "complete", Severity.green, "");
    for (ExtractedField field : fields) document.addField(field);
    return document;
  }

  private ExtractedField field(String label, String value) {
    return new ExtractedField(label, value, "test", 95, "x1 y1 w1 h1", Severity.green);
  }
}
