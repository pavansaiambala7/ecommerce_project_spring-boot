package com.shopkart.product.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.shopkart.product.model.Product;
import com.shopkart.product.search.embedding.SearchEmbedder;

@ExtendWith(MockitoExtension.class)
class EmbeddingServiceTest {

	@Mock
	private SearchEmbedder embedder;

	@Mock
	private JdbcTemplate jdbc;

	private EmbeddingService embeddingService;

	@BeforeEach
	void setUp() {
		embeddingService = new EmbeddingService(embedder, jdbc);
	}

	private static List<EmbeddingService.Row> rows(int count) {
		return IntStream.rangeClosed(1, count)
				.mapToObj(i -> new EmbeddingService.Row(i, "item " + i))
				.toList();
	}

	private void embedsEverything() {
		when(embedder.embedDocuments(anyList())).thenAnswer(invocation -> {
			List<?> texts = invocation.getArgument(0);
			return texts.stream().map(t -> new float[384]).toList();
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void embedMissing_batchesInsteadOfOneCallPerProduct() {
		when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(rows(600));
		embedsEverything();

		int embedded = embeddingService.embedMissing();

		assertEquals(600, embedded);
		// 600 products in batches of 256: three calls, not six hundred.
		verify(embedder, times(3)).embedDocuments(anyList());
	}

	@Test
	@SuppressWarnings("unchecked")
	void embedMissing_survivesAFailedBatch() {
		when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(rows(300));
		when(embedder.embedDocuments(anyList()))
				.thenThrow(new IllegalStateException("bad batch"))
				.thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).stream().map(t -> new float[384])
						.toList());

		int embedded = embeddingService.embedMissing();

		assertEquals(44, embedded, "the second batch is embedded though the first failed");
	}

	@Test
	void embedQuery_goesThroughTheSearchEmbedder() {
		when(embedder.embedQuery("organic fruit")).thenReturn(new float[384]);

		assertEquals(384, embeddingService.embedQuery("organic fruit").length);
	}

	@Test
	@SuppressWarnings("unchecked")
	void embedProduct_readsTheProductByIdAndWritesItsVector() {
		// The product is read back by id: this runs after the edit committed, on
		// another thread, where the entity it was handed is detached.
		Product product = new Product();
		product.setId(7);
		String text = EmbeddingService.productText("Fresh Apple", "Orchard Co", "Fruits", "Juicy red apple");
		when(jdbc.query(anyString(), any(RowMapper.class), eq(6), eq(1)))
				.thenReturn(List.of(new EmbeddingService.Row(7, text)));
		embedsEverything();

		embeddingService.embedProduct(product);

		ArgumentCaptor<List<String>> texts = ArgumentCaptor.forClass(List.class);
		verify(embedder).embedDocuments(texts.capture());
		String embedded = texts.getValue().get(0);
		assertTrue(embedded.contains("Fresh Apple"), "name belongs in the embedded text");
		assertTrue(embedded.contains("Orchard Co"), "brand is what shoppers search by");
		assertTrue(embedded.contains("Fruits"), "category gives the vector its neighbourhood");
		verify(jdbc).batchUpdate(anyString(), anyList());
	}
}
