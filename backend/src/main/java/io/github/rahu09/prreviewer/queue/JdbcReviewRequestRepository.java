package io.github.rahu09.prreviewer.queue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class JdbcReviewRequestRepository implements ReviewRequestRepository {

	private static final Logger log = LoggerFactory.getLogger(JdbcReviewRequestRepository.class);

	/** Key of the transaction-level advisory lock that serialises claims. Any fixed number unique to this app works. */
	static final long CLAIM_LOCK_KEY = 0x5052_5251_0001L; // "PRRQ" + 1

	private final JdbcClient jdbc;
	private final TransactionTemplate claimTx;

	public JdbcReviewRequestRepository(JdbcClient jdbc, PlatformTransactionManager transactions) {
		this.jdbc = jdbc;
		// Always its own short transaction, even if a caller has one open: the advisory lock is released at its commit.
		this.claimTx = new TransactionTemplate(transactions);
		this.claimTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	// One statement decides everything. "xmax = 0" is true only for a freshly inserted row; an updated (requeued) row
	// has a non-zero xmax. When the WHERE of DO UPDATE is false, nothing is returned: the request was left alone.
	@Override
	public EnqueueResult enqueue(NewRequest r) {
		return jdbc.sql("""
				INSERT INTO review_requests (id, repo, pr_number, head_sha, config_version, status, attempts, next_attempt_at, created_at, updated_at)
				VALUES (:id, :repo, :prNumber, :headSha, :configVersion, 'QUEUED', 0, now(), now(), now())
				ON CONFLICT (repo, pr_number, head_sha, config_version) DO UPDATE
				    SET status = 'QUEUED', attempts = 0, next_attempt_at = now(), last_error = NULL,
				        locked_at = NULL, claim_id = NULL, updated_at = now()
				    WHERE review_requests.status IN ('FAILED', 'SKIPPED', 'SUPERSEDED')
				RETURNING (xmax = 0) AS inserted
				""")
				.param("id", UUID.randomUUID())
				.param("repo", r.repo())
				.param("prNumber", r.prNumber())
				.param("headSha", r.headSha())
				.param("configVersion", r.configVersion())
				.query(Boolean.class)
				.optional()
				.map(inserted -> inserted ? EnqueueResult.CREATED : EnqueueResult.REQUEUED)
				.orElse(EnqueueResult.UNCHANGED);
	}

	@Override
	public int supersedeOlder(String repo, int prNumber, String headSha) {
		return jdbc.sql("""
				UPDATE review_requests SET status = 'SUPERSEDED', updated_at = now()
				WHERE repo = :repo AND pr_number = :prNumber AND head_sha <> :headSha AND status = 'QUEUED'
				""")
				.param("repo", repo)
				.param("prNumber", prNumber)
				.param("headSha", headSha)
				.update();
	}

	/*
	 * 1. The advisory lock makes claims take turns (cheap at about one claim a second, and it makes the daily cap of
	 *    Chunk 13 exact).
	 * 2. ONE statement picks and updates the row: a SELECT followed by a separate UPDATE would let two workers pick the
	 *    same row. SKIP LOCKED makes a second claimer pass over a row another transaction holds, instead of waiting.
	 * 3. NOT EXISTS skips PRs that already have a RUNNING request; the partial unique index is the real guarantee. A
	 *    unique violation means "nothing claimed". It is caught OUTSIDE the template, after the rollback, because the
	 *    Postgres transaction is unusable once a statement failed.
	 */
	@Override
	public Optional<ReviewRequest> claimNext() {
		try {
			return claimTx.execute(_ -> {
				jdbc.sql("SELECT pg_advisory_xact_lock(:key)").param("key", CLAIM_LOCK_KEY).query().listOfRows(); // returns void
				return jdbc.sql("""
						UPDATE review_requests
						SET status = 'RUNNING', locked_at = now(), claim_id = :claimId, attempts = attempts + 1,
						    first_claimed_at = COALESCE(first_claimed_at, now()), updated_at = now()
						WHERE id = (
						    SELECT r.id FROM review_requests r
						    WHERE r.status = 'QUEUED' AND r.next_attempt_at <= now()
						      AND NOT EXISTS (SELECT 1 FROM review_requests x
						                      WHERE x.repo = r.repo AND x.pr_number = r.pr_number AND x.status = 'RUNNING')
						    ORDER BY r.created_at, r.id
						    FOR UPDATE SKIP LOCKED
						    LIMIT 1)
						RETURNING *
						""")
						.param("claimId", UUID.randomUUID())
						.query(JdbcReviewRequestRepository::map)
						.optional();
			});
		}
		catch (DuplicateKeyException e) {
			log.warn("Claim refused by the one-running-request-per-PR index; nothing claimed: {}", e.getMostSpecificCause().getMessage());
			return Optional.empty();
		}
	}

	@Override
	public Optional<ReviewRequest> find(UUID id) {
		return jdbc.sql("SELECT * FROM review_requests WHERE id = :id").param("id", id).query(JdbcReviewRequestRepository::map).optional();
	}

	static ReviewRequest map(ResultSet rs, int rowNum) throws SQLException {
		return new ReviewRequest(
				rs.getObject("id", UUID.class),
				rs.getString("repo"),
				rs.getInt("pr_number"),
				rs.getString("head_sha"),
				rs.getString("config_version"),
				RequestStatus.valueOf(rs.getString("status")),
				rs.getInt("attempts"),
				instant(rs, "next_attempt_at"),
				instant(rs, "locked_at"),
				rs.getObject("claim_id", UUID.class),
				instant(rs, "first_claimed_at"),
				rs.getString("last_error"),
				rs.getObject("latest_run_id", UUID.class),
				instant(rs, "created_at"),
				instant(rs, "updated_at"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}
}
