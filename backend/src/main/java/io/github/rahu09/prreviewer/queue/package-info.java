/**
 * The durable review queue in Postgres (ADR-0021): review requests stored with the webhook delivery in one transaction,
 * claimed one at a time with {@code FOR UPDATE SKIP LOCKED} and processed by {@code ReviewWorker}.
 */
package io.github.rahu09.prreviewer.queue;
