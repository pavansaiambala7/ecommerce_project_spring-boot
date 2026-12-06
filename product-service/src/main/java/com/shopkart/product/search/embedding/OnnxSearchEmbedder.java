package com.shopkart.product.search.embedding;

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;

/**
 * A {@link SearchEmbedder} over an in-process ONNX model: no network call, no
 * key, no quota, and the same answer every time.
 *
 * <p>Batches go to LangChain4j's {@code embedAll}, which already spreads the
 * texts across a thread per CPU core; one ONNX session is safe to share
 * between those threads.
 */
public class OnnxSearchEmbedder implements SearchEmbedder {

	private final String name;
	private final EmbeddingModel model;
	private final int dimension;
	private final String queryPrefix;
	private final String documentPrefix;

	/**
	 * @param queryPrefix    prepended to every query, "" for none
	 * @param documentPrefix prepended to every product text, "" for none
	 */
	public OnnxSearchEmbedder(String name, EmbeddingModel model, String queryPrefix, String documentPrefix) {
		this.name = name;
		this.model = model;
		this.queryPrefix = queryPrefix == null ? "" : queryPrefix;
		this.documentPrefix = documentPrefix == null ? "" : documentPrefix;
		this.dimension = model.embed("dimension probe").content().vector().length;
	}

	@Override
	public String name() {
		return name;
	}

	@Override
	public int dimension() {
		return dimension;
	}

	@Override
	public float[] embedQuery(String query) {
		return SearchEmbedder.normalise(model.embed(queryPrefix + query).content().vector());
	}

	@Override
	public List<float[]> embedDocuments(List<String> documents) {
		List<TextSegment> segments = documents.stream().map(d -> TextSegment.from(documentPrefix + d)).toList();
		List<Embedding> embeddings = model.embedAll(segments).content();
		List<float[]> vectors = new ArrayList<>(embeddings.size());
		for (Embedding e : embeddings) {
			vectors.add(SearchEmbedder.normalise(e.vector()));
		}
		return vectors;
	}
}
