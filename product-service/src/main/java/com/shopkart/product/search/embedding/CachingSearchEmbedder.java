package com.shopkart.product.search.embedding;

import java.time.Duration;
import java.util.List;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.shopkart.product.search.understanding.TextNormaliser;

/**
 * The search embedder as the application sees it: the configured model, with
 * query vectors cached.
 *
 * <p>Searches repeat - the storefront's popular queries, a shopper paging
 * through results, the same query from the search box and the assistant - and
 * an embedding is a pure function of its text. Ten thousand vectors of 384
 * floats is about 15 MB; a day is long enough to cover a day's traffic pattern
 * and short enough that a model change reaches every query by tomorrow even if
 * nobody calls {@link #use}.
 *
 * <p>The model can be replaced at runtime with {@link #use}, which also empties
 * the cache. The application never does; the search evaluation does, to
 * compare models within one run.
 */
public class CachingSearchEmbedder implements SearchEmbedder {

	private volatile SearchEmbedder delegate;
	private final Cache<String, float[]> queries = Caffeine.newBuilder()
			.maximumSize(10_000)
			.expireAfterWrite(Duration.ofHours(24))
			.recordStats()
			.build();

	public CachingSearchEmbedder(SearchEmbedder delegate) {
		this.delegate = delegate;
	}

	public void use(SearchEmbedder model) {
		this.delegate = model;
		queries.invalidateAll();
	}

	public SearchEmbedder current() {
		return delegate;
	}

	@Override
	public String name() {
		return delegate.name();
	}

	@Override
	public int dimension() {
		return delegate.dimension();
	}

	/** Keyed by the normalised text: "iPhone 15" and "iphone  15" are one entry. */
	@Override
	public float[] embedQuery(String query) {
		SearchEmbedder model = delegate;
		return queries.get(TextNormaliser.normalise(query), model::embedQuery).clone();
	}

	@Override
	public List<float[]> embedDocuments(List<String> documents) {
		return delegate.embedDocuments(documents);
	}

	public long cachedQueries() {
		return queries.estimatedSize();
	}
}
