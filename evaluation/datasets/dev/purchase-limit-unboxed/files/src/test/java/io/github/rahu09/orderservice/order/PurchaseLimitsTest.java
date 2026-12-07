package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PurchaseLimitsTest {

	private final PurchaseLimits limits = new PurchaseLimits();

	@Test
	void unlimitedSkusAreNeverRejected() {
		for (int i = 0; i < 5; i++) {
			assertThatCode(() -> limits.claim("c-1", "sku-1")).doesNotThrowAnyException();
		}
	}

	@Test
	void theLimitIsPerCustomer() {
		limits.claim("c-1", "sku-free-sample");

		assertThatCode(() -> limits.claim("c-2", "sku-free-sample")).doesNotThrowAnyException();
		assertThatThrownBy(() -> limits.claim("c-1", "sku-free-sample")).isInstanceOf(PurchaseLimitException.class);
	}

	@Test
	void largeLimitsAreEnforcedToo() {
		for (int day = 0; day < 365; day++) {
			limits.claim("c-1", "sku-daily-box");
		}

		assertThatThrownBy(() -> limits.claim("c-1", "sku-daily-box")).isInstanceOf(PurchaseLimitException.class);
	}
}
