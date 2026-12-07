package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class StockServiceTest {

	private final StockService service = new StockService();

	@Test
	void reservingTakesUnitsFromStock() {
		service.restock("sku-1", 5);

		assertThat(service.reserve("sku-1", 3).available()).isEqualTo(2);
	}

	@Test
	void reservingMoreThanIsLeftFails() {
		service.restock("sku-1", 2);

		assertThatThrownBy(() -> service.reserve("sku-1", 3)).isInstanceOf(OutOfStockException.class);
		assertThat(service.level("sku-1").available()).isEqualTo(2);
	}
}
