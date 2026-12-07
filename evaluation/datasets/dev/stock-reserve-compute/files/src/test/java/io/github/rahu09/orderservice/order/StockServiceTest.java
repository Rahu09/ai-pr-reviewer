package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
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

	@Test
	void concurrentReservationsNeverOversell() throws Exception {
		service.restock("sku-1", 100);
		AtomicInteger reserved = new AtomicInteger();
		try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < 200; i++) {
				pool.submit(() -> {
					try {
						service.reserve("sku-1", 1);
						reserved.incrementAndGet();
					} catch (OutOfStockException expected) {
						// more requests than stock: the rest must fail
					}
				});
			}
		}

		assertThat(reserved.get()).isEqualTo(100);
		assertThat(service.level("sku-1").available()).isZero();
	}
}
