package com.shopkart.product.search.embedding;

import java.util.List;

/**
 * The model that turns text into search vectors, in one place.
 *
 * <p>Queries and products are embedded through different methods because
 * retrieval models are often asymmetric: e5 wants "query: " in front of a
 * search and "passage: " in front of a product, and gets measurably worse
 * without them. Callers never add prefixes; the embedder knows its model.
 *
 * <p>Every vector returned has unit length, so cosine distance in pgvector and
 * a plain dot product agree, whatever the model itself returns.
 */
public interface SearchEmbedder {

	/** A short identifier, recorded with evaluation results ("bge-small-en-v1.5-q"). */
	String name();

	int dimension();

	float[] embedQuery(String query);

	List<float[]> embedDocuments(List<String> documents);

	/** Scales a vector to unit length in place and returns it. */
	static float[] normalise(float[] v) {
		double sum = 0;
		for (float x : v) {
			sum += x * x;
		}
		double norm = Math.sqrt(sum);
		if (norm > 0) {
			for (int i = 0; i < v.length; i++) {
				v[i] = (float) (v[i] / norm);
			}
		}
		return v;
	}
}
