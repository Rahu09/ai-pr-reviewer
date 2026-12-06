/**
 * Guideline RAG (ADR-0006): read the repo's guideline markdown, chunk it by rule, embed it locally, and retrieve the few rules relevant to a change. {@code GuidelineContext} is the entry point. Sub-packages: model (data in flight), index (chunking, ingestion, storage), retrieval (query, vector search, ranking).
 */
package io.github.rahu09.prreviewer.knowledge;
