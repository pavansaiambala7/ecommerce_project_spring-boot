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
	 * Absolute ceiling on cosine distance for a vector hit. This is what decides
	 * whether a query with no real match finds nothing, and distances mean
	 * different things to different models, so it is tuned per model (Phase 3:
	 * 0.35 for bge-small, 0.16 for multilingual-e5-small).
	 */
	private double maxVectorDistance = 0.35;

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

	/**
	 * Query understanding (spelling, synonyms, attributes, category guess). A
	 * switch so the evaluation can measure search with and without it, and so it
	 * can be turned off without a deploy if it misreads queries in production.
	 */
	private boolean understanding = true;

	/**
	 * Added to the fused score of a product in the department the classifier
	 * predicts for the query. 0 turns the boost off. For scale: the best a single
	 * list can give is 1 / (rrfK + 1), about 0.016.
	 */
	private double categoryBoost = 0.0;

	/** The boost applies only when the classifier is at least this sure. */
	private double categoryMinProbability = 0.5;

	/**
	 * Weights of the three candidate lists in the fusion: a list's vote for a
	 * product is weight / (rrfK + rank). 1, 1 and 0 is the unweighted fusion
	 * of Phases 2 to 4, with no trigram list at all.
	 */
	private double keywordWeight = 1.0;
	private double vectorWeight = 1.25;
	private double trigramWeight = 1.0;

	/**
	 * Whether a query made only of model numbers ("iphone15", "128gb") is
	 * answered from text alone. The reasoning was that an embedding of a code is
	 * close to every code of the same shape; measured on the tuning queries it
	 * cost NDCG@10 (0.829 with it off, 0.818 on), so it is off.
	 */
	private boolean skipVectorForCodes = false;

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

	public boolean isUnderstanding() {
		return understanding;
	}

	public void setUnderstanding(boolean understanding) {
		this.understanding = understanding;
	}

	public double getCategoryBoost() {
		return categoryBoost;
	}

	public void setCategoryBoost(double categoryBoost) {
		this.categoryBoost = categoryBoost;
	}

	public double getKeywordWeight() {
		return keywordWeight;
	}

	public void setKeywordWeight(double keywordWeight) {
		this.keywordWeight = keywordWeight;
	}

	public double getVectorWeight() {
		return vectorWeight;
	}

	public void setVectorWeight(double vectorWeight) {
		this.vectorWeight = vectorWeight;
	}

	public double getTrigramWeight() {
		return trigramWeight;
	}

	public void setTrigramWeight(double trigramWeight) {
		this.trigramWeight = trigramWeight;
	}

	public boolean isSkipVectorForCodes() {
		return skipVectorForCodes;
	}

	public void setSkipVectorForCodes(boolean skipVectorForCodes) {
		this.skipVectorForCodes = skipVectorForCodes;
	}

	public double getCategoryMinProbability() {
		return categoryMinProbability;
	}

	public void setCategoryMinProbability(double categoryMinProbability) {
		this.categoryMinProbability = categoryMinProbability;
	}
}
