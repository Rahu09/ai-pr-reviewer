package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Orders placed on one business day and their revenue. */
public record DailySummary(LocalDate date, int orders, BigDecimal revenue) {
}
