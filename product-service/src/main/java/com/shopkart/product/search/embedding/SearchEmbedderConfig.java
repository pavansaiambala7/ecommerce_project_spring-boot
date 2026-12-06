package com.shopkart.product.search.embedding;

import java.nio.file.Files;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.langchain4j.model.embedding.onnx.PoolingMode;
import dev.langchain4j.model.embedding.onnx.OnnxEmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallenv15q.BgeSmallEnV15QuantizedEmbeddingModel;

/**
 * Which model embeds search text: chosen by {@code app.search.embedding.model},
 * loaded once at startup and warmed before the first shopper's query.
 *
 * <p>Warming matters because ONNX Runtime builds its execution plan on the
 * first call: measured cold, that first search would take several hundred
 * milliseconds longer than every one after it.
 */
@Configuration
public class SearchEmbedderConfig {

	private static final Logger log = LoggerFactory.getLogger(SearchEmbedderConfig.class);

	public static final String BGE = "bge-small-en-v1.5-q";
	public static final String E5 = "multilingual-e5-small-q";

	/** The instruction BGE's authors suggest for short retrieval queries. */
	public static final String BGE_QUERY_INSTRUCTION = "Represent this sentence for searching relevant passages: ";

	@Bean
	public CachingSearchEmbedder searchEmbedder(
			@Value("${app.search.embedding.model:" + E5 + "}") String model,
			@Value("${app.search.embedding.bge-query-instruction:false}") boolean bgeInstruction,
			@Value("${app.search.embedding.e5-dir:}") String e5Dir) {
		long start = System.currentTimeMillis();
		SearchEmbedder embedder = switch (model) {
			case BGE -> bge(bgeInstruction);
			case E5 -> e5(Path.of(e5Dir));
			default -> throw new IllegalArgumentException("Unknown app.search.embedding.model: " + model);
		};
		embedder.embedQuery("warm up");
		log.info("Search embedder {} ({} dimensions) loaded and warmed in {} ms", embedder.name(),
				embedder.dimension(), System.currentTimeMillis() - start);
		return new CachingSearchEmbedder(embedder);
	}

	/**
	 * bge-small-en-v1.5, quantized, as LangChain4j packages it: the model and its
	 * tokenizer ship inside the jar, so there is nothing to download or mount.
	 */
	public static SearchEmbedder bge(boolean queryInstruction) {
		return new OnnxSearchEmbedder(queryInstruction ? BGE + "+instruction" : BGE,
				new BgeSmallEnV15QuantizedEmbeddingModel(), queryInstruction ? BGE_QUERY_INSTRUCTION : "", "");
	}

	/**
	 * multilingual-e5-small, quantized ONNX export, from a directory holding
	 * {@code model_quantized.onnx} and {@code tokenizer.json}. e5 was trained
	 * with "query: " and "passage: " prefixes and expects them; mean pooling is
	 * how it was trained to produce one vector per text.
	 */
	public static SearchEmbedder e5(Path dir) {
		Path model = dir.resolve("model_quantized.onnx");
		Path tokenizer = dir.resolve("tokenizer.json");
		if (!Files.exists(model) || !Files.exists(tokenizer)) {
			throw new IllegalStateException("e5 model files not found in " + dir.toAbsolutePath()
					+ ": run product-service/tools/fetch-e5-model.sh, or set SEARCH_EMBEDDING_MODEL=" + BGE
					+ " and SEARCH_MAX_VECTOR_DISTANCE=0.35");
		}
		return new OnnxSearchEmbedder(E5,
				new OnnxEmbeddingModel(model.toString(), tokenizer.toString(), PoolingMode.MEAN), "query: ",
				"passage: ");
	}
}
