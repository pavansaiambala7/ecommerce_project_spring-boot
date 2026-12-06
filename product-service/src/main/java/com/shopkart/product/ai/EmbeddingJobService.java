package com.shopkart.product.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;

/**
 * Embeds the catalogue in the background, one batch at a time.
 *
 * <p>The model is in process, so there is no quota to wait out: a batch either
 * embeds or fails on its own content. What a fifty-thousand product run still
 * has to survive, and how:
 *
 * <ul>
 * <li><b>A poison batch.</b> An error is retried a few times, then that batch
 * is skipped and counted, so one bad row cannot stall the other forty-nine
 * thousand.</li>
 * <li><b>A broken model.</b> If nothing at all has embedded, the job stops
 * rather than skipping the whole catalogue one batch at a time.</li>
 * <li><b>Restarts.</b> Progress is the vectors in the database. Starting again
 * after a deploy simply continues with whatever is still missing.</li>
 * </ul>
 *
 * <p>Only one job runs at a time; starting while one is running returns its
 * status instead of launching a second copy that would compete for the same
 * cores.
 */
@Service
public class EmbeddingJobService {

	private static final Logger log = LoggerFactory.getLogger(EmbeddingJobService.class);

	private static final int RETRIES_PER_BATCH = 3;

	public enum State {
		IDLE, RUNNING, COMPLETED, STOPPED, FAILED
	}

	/**
	 * @param remaining         products still without a vector, read fresh from
	 *                          the database on every status request
	 * @param productsPerSecond throughput of this run so far
	 */
	public record Status(State state, boolean full, int embedded, int skipped, long remaining,
			Instant startedAt, Instant finishedAt, String lastError, String model, double productsPerSecond) {
	}

	private final EmbeddingService embeddingService;
	private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "embedding-job");
		thread.setDaemon(true);
		return thread;
	});

	private volatile State state = State.IDLE;
	private volatile boolean full;
	private volatile int embedded;
	private volatile int skipped;
	private volatile Instant startedAt;
	private volatile Instant finishedAt;
	private volatile String lastError;
	private volatile boolean stopRequested;

	public EmbeddingJobService(EmbeddingService embeddingService) {
		this.embeddingService = embeddingService;
	}

	public synchronized Status start(boolean fullReindex) {
		if (state == State.RUNNING) {
			return status();
		}
		state = State.RUNNING;
		full = fullReindex;
		embedded = 0;
		skipped = 0;
		startedAt = Instant.now();
		finishedAt = null;
		lastError = null;
		stopRequested = false;
		executor.submit(this::run);
		log.info("Embedding job started (full={}, model={})", fullReindex, embeddingService.modelName());
		return status();
	}

	/** Asks the job to stop after the batch in flight. Resuming later loses nothing. */
	public Status stop() {
		stopRequested = true;
		return status();
	}

	public Status status() {
		long remaining;
		try {
			remaining = embeddingService.countMissing();
		} catch (Exception e) {
			remaining = -1;
		}
		double seconds = startedAt == null ? 0
				: Duration.between(startedAt, finishedAt != null ? finishedAt : Instant.now()).toMillis() / 1000.0;
		return new Status(state, full, embedded, skipped, remaining, startedAt, finishedAt, lastError,
				embeddingService.modelName(), seconds > 0 ? embedded / seconds : 0);
	}

	private void run() {
		int cursor = 0;
		int failures = 0;
		try {
			while (!stopRequested) {
				List<EmbeddingService.Row> batch = embeddingService.nextBatch(cursor, !full,
						EmbeddingService.BATCH_SIZE);
				if (batch.isEmpty()) {
					state = State.COMPLETED;
					break;
				}
				int lastId = batch.get(batch.size() - 1).id();
				try {
					embedded += embeddingService.embedBatch(batch);
					cursor = lastId;
					failures = 0;
				} catch (Exception e) {
					failures++;
					lastError = summarise(e);
					log.warn("Embedding batch after id {} failed (attempt {}): {}", cursor, failures, lastError);
					if (failures < RETRIES_PER_BATCH) {
						TimeUnit.MILLISECONDS.sleep(500);
						continue;
					}
					if (embedded == 0) {
						fail("Embedding is not working, so the job stopped: " + lastError);
						break;
					}
					skipped += batch.size();
					cursor = lastId;
					failures = 0;
				}
			}
			if (state == State.RUNNING) {
				state = State.STOPPED;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			state = State.STOPPED;
		} catch (Throwable t) {
			fail(summarise(t));
		} finally {
			finishedAt = Instant.now();
			log.info("Embedding job finished: state={} embedded={} skipped={} in {}", state, embedded, skipped,
					Duration.between(startedAt, finishedAt));
		}
	}

	private void fail(String message) {
		lastError = message;
		state = State.FAILED;
	}

	private static String summarise(Throwable e) {
		String message = e.getClass().getSimpleName() + ": " + e.getMessage();
		return message.length() > 300 ? message.substring(0, 300) : message;
	}

	@PreDestroy
	void shutdown() {
		stopRequested = true;
		executor.shutdownNow();
	}
}
