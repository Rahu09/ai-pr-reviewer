/**
 * The durable review queue in Postgres (ADR-0021): review requests stored with the webhook delivery in one transaction,
 * and claimed one at a time with {@code FOR UPDATE SKIP LOCKED}. The worker that processes them arrives in Chunk 13.
 */
package io.github.rahu09.prreviewer.queue;
