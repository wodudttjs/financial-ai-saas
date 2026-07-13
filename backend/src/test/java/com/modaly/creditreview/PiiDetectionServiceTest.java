package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PiiDetectionServiceTest {
  private final PiiDetectionService service = new PiiDetectionService();

  @Test
  void masksKoreanResidentPhoneAndAccountLikeNumbers() {
    String text = "resident 900101-1234567, phone 010-1234-5678, account 110-123-123456";

    String masked = service.mask(text);

    assertThat(service.count(text)).isEqualTo(3);
    assertThat(masked).doesNotContain("900101-1234567", "010-1234-5678", "110-123-123456");
    assertThat(masked).contains("900101-*******", "010-****-5678", "110-****-****");
  }

  @Test
  void keepsBusinessNumberAvailableForCreditReviewRules() {
    String text = "business number 101-11-10073, date 2026-02-02, account 110-123-123456";

    String masked = service.mask(text);

    assertThat(service.count(text)).isEqualTo(1);
    assertThat(masked).contains("101-11-10073", "2026-02-02", "110-****-****");
  }
}
