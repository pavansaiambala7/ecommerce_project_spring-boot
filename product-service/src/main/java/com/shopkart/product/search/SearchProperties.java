package com.shopkart.product.search;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Search's tunable numbers, under {@code app.search.*}.
 *
 * <p>Read on every search rather than copied into final fields at startup, so
 * the evaluation can sweep a value (a cutoff, a weight) across runs in one
 * application context instead of restarting Spring for every point of a grid.
 * Every default below was chosen on the tuning queries; SEARCH_RESULTS.md has
 * the run that chose it.
 */
@Component
@ConfigurationProperties("app.search")
public class SearchProperties {

	/**
	 * Absolute ceiling on cosine distance for a vector hit. A backstop only: the
	 * relative cutoff below does the real work.
	 */
	private double maxVectorDistance = 0.40;

	/**
	 * A vector hit counts only if it is within this distance of the best hit for
	 * the same query.
	 *
	 * <p>A fixed cutoff assumes every query lands at the same distance from its
	 * matches, and they do not: a precise query sits close to its products and a
	 * vague one far from all of them, so one number either cuts the vague query's
	 * real matches or keeps the precise query's noise. Measured relative to the
	 * best hit, the cutoff follows the query.
	 */
	private double vectorMargin = 0.10;

	/** Rows each retrieval list contributes before fusion. */
	private int candidatePool = 200;

	/**
	 * RRF damping constant. 60 is the value from the original TREC work: large
	 * enough that the top few ranks do not dominate, small enough that deep
	 * results still contribute little.
	 */
	private int rrfK = 60;

	public double getMaxVectorDistance() {
		return maxVectorDistance;
	}

	public void setMaxVectorDistance(double maxVectorDistance) {
		this.maxVectorDistance = maxVectorDistance;
	}

	public double getVectorMargin() {
		return vectorMargin;
	}

	public void setVectorMargin(double vectorMargin) {
		this.vectorMargin = vectorMargin;
	}

	public int getCandidatePool() {
		return candidatePool;
	}

	public void setCandidatePool(int candidatePool) {
		this.candidatePool = candidatePool;
	}

	public int getRrfK() {
		return rrfK;
	}

	public void setRrfK(int rrfK) {
		this.rrfK = rrfK;
	}
}
