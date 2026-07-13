package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class RuleThresholdServicePersistenceTest {
  @Autowired RuleThresholdService thresholds;
  @Autowired RuleThresholdSettingRepository repository;

  @Test
  void defaultsAreSeededAndUpdatesArePersisted() {
    assertThat(repository.findById("address")).isPresent();

    RuleThresholdResponse updated = thresholds.update("custom-threshold-test", new RuleThresholdUpdateRequest(95d, 75d, 10d));

    assertThat(updated.green()).isEqualTo(95d);
    RuleThresholdSetting saved = repository.findById("custom-threshold-test").orElseThrow();
    assertThat(saved.green).isEqualTo(95d);
    assertThat(saved.yellow).isEqualTo(75d);
    assertThat(saved.red).isEqualTo(10d);
    assertThat(thresholds.list()).extracting(RuleThresholdResponse::ruleId).contains("custom-threshold-test");
  }
}
