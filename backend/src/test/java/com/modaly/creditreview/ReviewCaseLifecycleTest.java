package com.modaly.creditreview;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReviewCaseLifecycleTest {
  @Test
  void compactsSummaryFieldsBeforePersist() {
    ReviewCase review = new ReviewCase(new Organization("Modaly", PlanType.BUSINESS));
    review.companyName = "  " + "A ".repeat(260);
    review.representative = "B".repeat(160);
    review.businessNumber = "123-45-67890 " + "C".repeat(120);
    review.loanPurpose = "D".repeat(300);
    review.ownerName = "E".repeat(120);

    review.onCreate();

    assertThat(review.companyName).hasSize(120);
    assertThat(review.companyName).doesNotContain("  ");
    assertThat(review.representative).hasSize(80);
    assertThat(review.businessNumber).hasSize(40);
    assertThat(review.loanPurpose).hasSize(200);
    assertThat(review.ownerName).hasSize(80);
    assertThat(review.createdAt).isNotNull();
    assertThat(review.updatedAt).isNotNull();
  }
}
