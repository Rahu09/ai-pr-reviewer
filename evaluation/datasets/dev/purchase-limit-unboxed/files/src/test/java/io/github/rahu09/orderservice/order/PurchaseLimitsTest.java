package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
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

	@Test
	void aRejectedOrderGivesBackItsEarlierClaims() {
		limits.claim("c-1", "sku-free-sample");

		assertThatThrownBy(() -> limits.claimAll("c-1", List.of("sku-daily-box", "sku-free-sample")))
				.isInstanceOf(PurchaseLimitException.class);
		assertThat(limits.placed("c-1", "sku-daily-box")).isZero();
		assertThat(limits.placed("c-1", "sku-free-sample")).isEqualTo(1);
	}
}
