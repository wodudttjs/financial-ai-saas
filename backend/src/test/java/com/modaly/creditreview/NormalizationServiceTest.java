package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NormalizationServiceTest {
  private final NormalizationService service = new NormalizationService();

  @Test
  void normalizesBusinessNumber() {
    assertThat(service.businessNumber("123 45 67890")).isEqualTo("123-45-67890");
  }

  @Test
  void normalizesDateFormats() {
    assertThat(service.date("2026.07.04")).isEqualTo("2026-07-04");
    assertThat(service.date("2026년 7월 4일")).isEqualTo("2026-07-04");
  }

  @Test
  void calculatesAddressSimilarity() {
    assertThat(service.addressSimilarity("Seoul Gangnam Teheran-ro 142", "Seoul Gangnam Teheranro 142")).isGreaterThanOrEqualTo(90);
  }

  @Test
  void parsesPercent() {
    assertThat(service.percent("-31.5%")).isEqualTo(-31.5);
  }
}
