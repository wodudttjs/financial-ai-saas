package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvaluationServiceTest {
  @Test
  void comparesDatasetExtractionResultsWithGroundTruth() {
    NormalizationService normalization = new NormalizationService();
    DocumentExtractionService extraction = new DocumentExtractionService(
        (bytes, fileName, mimeType) -> "",
        (documentType, rawText, reviewPrompt) -> {
          throw new AssertionError("evaluation should use deterministic extraction");
        },
        new AiProperties("test-key", "gpt-5.4-mini", "local-tesseract", "", "", "", ""),
        new ObjectMapper(),
        normalization,
        new PiiDetectionService()
    );
    EvaluationService service = new EvaluationService(
        new ObjectMapper(),
        extraction,
        new RuleEngineService(new RuleThresholdService(), normalization),
        new QualityService(),
        normalization
    );

    EvaluationRunResponse response = service.run();

    assertThat(response.caseCount()).isEqualTo(50);
    assertThat(response.documentCount()).isEqualTo(250);
    assertThat(response.overallAccuracy()).isGreaterThanOrEqualTo(80);
    assertThat(response.fieldAccuracy()).containsKeys("businessNumber", "expiryDate", "debtRatio");
    assertThat(response.warnings()).isInstanceOf(List.class);
  }
}
