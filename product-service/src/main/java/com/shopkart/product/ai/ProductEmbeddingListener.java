package com.shopkart.product.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.shopkart.product.model.Product;
import com.shopkart.product.service.ProductChanged;

/**
 * Embeds a product an administrator created or edited.
 *
 * <p>Products created one at a time used to get no vector at all - only a bulk
 * import or a manual reindex embedded anything - so a new product was
 * invisible to semantic search, and an edited one kept the vector of its old
 * text.
 *
 * <p>After commit, so the embedding reads the saved row and a rolled-back edit
 * embeds nothing; asynchronous, so the administrator's request does not wait
 * for the model. If embedding fails the old vector is cleared rather than left
 * describing text the product no longer has, and the embedding job, which
 * embeds every product without a vector, picks it up on its next run.
 */
@Component
public class ProductEmbeddingListener {

	private static final Logger log = LoggerFactory.getLogger(ProductEmbeddingListener.class);

	private final EmbeddingService embeddingService;
	private final JdbcTemplate jdbc;

	public ProductEmbeddingListener(EmbeddingService embeddingService, JdbcTemplate jdbc) {
		this.embeddingService = embeddingService;
		this.jdbc = jdbc;
	}

	@Async
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onProductChanged(ProductChanged event) {
		Product product = new Product();
		product.setId(event.productId());
		try {
			embeddingService.embedProduct(product);
		} catch (Exception e) {
			log.warn("Could not embed product {}; cleared its vector for the next embedding run: {}",
					event.productId(), e.getMessage());
			jdbc.update("UPDATE product SET embedding = NULL WHERE product_id = ?", event.productId());
		}
	}
}
