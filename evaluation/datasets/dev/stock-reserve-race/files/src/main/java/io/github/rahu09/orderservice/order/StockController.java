package io.github.rahu09.orderservice.order;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/stock-levels")
public class StockController {

	private final StockService stock;

	public StockController(StockService stock) {
		this.stock = stock;
	}

	@GetMapping("/{sku}")
	public StockLevel level(@PathVariable String sku) {
		return stock.level(sku);
	}

	@PostMapping("/{sku}/restock")
	public StockLevel restock(@PathVariable String sku, @Valid @RequestBody StockChange change) {
		return stock.restock(sku, change.quantity());
	}

	@PostMapping("/{sku}/reserve")
	public StockLevel reserve(@PathVariable String sku, @Valid @RequestBody StockChange change) {
		return stock.reserve(sku, change.quantity());
	}
}
