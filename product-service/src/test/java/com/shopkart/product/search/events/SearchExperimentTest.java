package com.shopkart.product.search.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.shopkart.product.search.SearchProperties;

class SearchExperimentTest {

	private static SearchExperiment experiment(String name, int percent, Map<String, String> treatment) {
		SearchExperiment e = new SearchExperiment();
		e.setName(name);
		e.setTreatmentPercent(percent);
		e.setTreatment(new java.util.LinkedHashMap<>(treatment));
		return e;
	}

	@Test
	void noExperimentMeansEveryoneIsControlWithTheConfiguredSettings() {
		SearchExperiment none = new SearchExperiment();
		SearchProperties configured = new SearchProperties();

		assertEquals(SearchExperiment.CONTROL, none.assign("session-1"));
		assertSame(configured, none.settingsFor(SearchExperiment.CONTROL, configured));
		assertEquals("control", none.label(SearchExperiment.CONTROL));
	}

	@Test
	void aShopperStaysInTheSameArm() {
		SearchExperiment e = experiment("sales", 50, Map.of("sales-weight", "0.1"));

		String first = e.assign("session-42");
		for (int i = 0; i < 20; i++) {
			assertEquals(first, e.assign("session-42"));
		}
	}

	@Test
	void theSplitIsRoughlyTheConfiguredShare() {
		SearchExperiment e = experiment("sales", 30, Map.of("sales-weight", "0.1"));

		long treated = IntStream.range(0, 10_000)
				.filter(i -> e.assign("session-" + i).equals(SearchExperiment.TREATMENT)).count();

		assertTrue(treated > 2_700 && treated < 3_300, "about 30% of 10,000, was " + treated);
	}

	@Test
	void theTreatmentOverridesACopyNeverTheSharedSettings() {
		SearchExperiment e = experiment("sales", 50, Map.of("sales-weight", "0.1", "trigram-weight", "0.5"));
		SearchProperties configured = new SearchProperties();

		SearchProperties treated = e.settingsFor(SearchExperiment.TREATMENT, configured);

		assertEquals(0.1, treated.getSalesWeight(), 1e-9);
		assertEquals(0.5, treated.getTrigramWeight(), 1e-9);
		assertEquals(0.0, configured.getSalesWeight(), 1e-9, "the configured settings are untouched");
		assertEquals(configured.getVectorWeight(), treated.getVectorWeight(), 1e-9, "everything else is copied");
		assertEquals("sales/treatment", e.label(SearchExperiment.TREATMENT));
	}
}
