package com.shopkart.product.search.understanding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** The pure parts of query understanding, without a database. */
class QueryPartsTest {

	// ---------------------------------------------------------------- normalise

	@Test
	void normalisationFoldsWidthCaseAndSpacing() {
		assertEquals("iphone15 pro", TextNormaliser.normalise("  ＩＰｈｏｎｅ１５   Pro "));
	}

	@Test
	void lettersAndDigitsAreSplitForTheSecondForm() {
		assertEquals("iphone 15", TextNormaliser.splitLettersFromDigits("iphone15"));
		assertEquals("35 ah battery", TextNormaliser.splitLettersFromDigits("35ah battery"));
	}

	// ---------------------------------------------------------------- attributes

	private final AttributeExtractor extractor = new AttributeExtractor(
			Map.of("samsung", "Samsung", "red chief", "Red Chief"),
			Map.of("laptops", 30, "laptop", 30, "mobiles", 22));

	@Test
	void pricePhrasesBecomeFiltersAndLeaveTheText() {
		var e = extractor.extract("phone under 10000");
		assertEquals("phone", e.remainder());
		assertEquals(new BigDecimal("10000"), e.maxPrice());

		e = extractor.extract("shoes above ₹2,000");
		assertEquals("shoes", e.remainder());
		assertEquals(new BigDecimal("2000"), e.minPrice());

		e = extractor.extract("headphones under 5k");
		assertEquals(new BigDecimal("5000"), e.maxPrice());

		e = extractor.extract("mixer grinder between 2000 and 5000");
		assertEquals("mixer grinder", e.remainder());
		assertEquals(new BigDecimal("2000"), e.minPrice());
		assertEquals(new BigDecimal("5000"), e.maxPrice());

		e = extractor.extract("watch below rs 1500");
		assertEquals(new BigDecimal("1500"), e.maxPrice());
	}

	@Test
	void aBrandWinsOverTheColourInsideIt() {
		var e = extractor.extract("red chief shoes");
		assertEquals("Red Chief", e.brand());
		assertNull(e.colour());
		assertEquals("shoes", e.remainder());
	}

	@Test
	void colourGenderAndSizeAreExtracted() {
		var e = extractor.extract("black running shoes for men size 9");
		assertEquals("black", e.colour());
		assertEquals("men", e.gender());
		assertEquals("9", e.size());
		assertEquals("running shoes", e.remainder());

		assertEquals("navy blue", extractor.extract("navy blue slim fit shirt").colour());
	}

	@Test
	void aCategoryIsTakenOnlyWhenItIsTheWholeQuery() {
		var e = extractor.extract("laptop under 50000");
		assertEquals(30, e.categoryId());
		assertEquals("", e.remainder());

		e = extractor.extract("laptop bag");
		assertNull(e.categoryId(), "a laptop bag is a bag");
		assertEquals("laptop bag", e.remainder());
	}

	// ---------------------------------------------------------------- spelling

	private final SpellCorrector speller = new SpellCorrector(
			Map.of("samsung", 400, "pressure", 50, "cooker", 60, "laptop", 300, "guitar", 90, "sneakers", 40,
					"headphone", 30, "sansui", 2),
			Set.of("chappal", "boat"));

	@Test
	void typosAreCorrectedToTheMostFrequentClosestWord() {
		assertEquals("samsung", speller.correct("samsng"));
		assertEquals("pressure", speller.correct("prssure"));
		assertEquals("laptop", speller.correct("laptpo"), "an adjacent swap is one edit");
		assertEquals("guitar", speller.correct("guitr"));
		assertEquals("sneakers", speller.correct("sneekers"));
		assertEquals("headphone", speller.correct("headfone"));
	}

	@Test
	void knownWordsCodesAndShortWordsAreLeftAlone() {
		assertEquals("chappal", speller.correct("chappal"), "a protected word is right as typed");
		assertEquals("g15x", speller.correct("g15x"), "anything with a digit is a code");
		assertEquals("lap", speller.correct("lap"), "three letters are too short to correct");
		assertEquals("helicopter", speller.correct("helicopter"), "nothing within two edits");
	}

	@Test
	void shortWordsGetOneEditNotTwo() {
		SpellCorrector s = new SpellCorrector(Map.of("chair", 10, "chairs", 5), Set.of());
		assertEquals("cheer", s.correct("cheer"), "two edits away is a different word, not a typo");
		assertEquals("chair", s.correct("chiar"), "one edit (a swap) still corrects");
		assertEquals("chairs", s.correct("chhairss"), "longer words still get two");
	}

	@Test
	void ordinaryEnglishIsNotATypo() {
		Set<String> english = EnglishWords.get();
		for (String word : List.of("ticket", "washing", "keep", "airline", "shiny")) {
			assertTrue(english.contains(word), word);
		}
		for (String typo : List.of("samsng", "headfone", "laptpo", "prssure", "guitr", "sneekers")) {
			assertTrue(!english.contains(typo), typo);
		}
		SpellCorrector s = new SpellCorrector(Map.of("cricket", 21, "jacket", 18), english);
		assertEquals("ticket", s.correct("ticket"), "not cricket: the shopper meant a ticket");
	}

	@Test
	void distanceCountsAnAdjacentSwapAsOneEdit() {
		assertEquals(1, SpellCorrector.distance("laptpo", "laptop"));
		assertEquals(2, SpellCorrector.distance("headfone", "headphone"));
	}

	// ---------------------------------------------------------------- category

	@Test
	void theClassifierLearnsDepartmentsFromTitles() {
		CategoryClassifier model = CategoryClassifier.train(List.of(
				Map.entry(22, "Samsung Galaxy M14 5G phone"), Map.entry(22, "Redmi Note 13 phone"),
				Map.entry(30, "Dell G15 gaming laptop"), Map.entry(30, "HP Pavilion laptop 16GB"),
				Map.entry(24, "Skybags laptop backpack 30L"), Map.entry(24, "Safari trolley bag 55cm")));

		var predictions = model.predict("gaming laptop", 3);
		assertEquals(30, predictions.get(0).categoryId());
		assertTrue(predictions.get(0).probability() > 0.5);
		assertEquals(1.0, model.predict("phone", 10).stream().mapToDouble(CategoryClassifier.Prediction::probability)
				.sum(), 1e-9, "probabilities over every category sum to one");
		assertTrue(model.predict("helicopter", 3).isEmpty(), "no known word, no prediction");
	}
}
