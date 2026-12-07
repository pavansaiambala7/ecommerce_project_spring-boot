package com.shopkart.product.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One search-as-you-type suggestion.
 *
 * @param text         the completed query, lower case the way marketplaces show it
 * @param categoryId   set when the suggestion is a department, so selecting it
 *                     browses that department instead of running a text search
 * @param categoryName display name of that department
 * @param kind         "popular" for a query other shoppers searched often;
 *                     absent for a completion from the catalogue's own words
 */
public record SuggestionResponse(String text, Integer categoryId, String categoryName,
		@JsonInclude(JsonInclude.Include.NON_NULL) String kind) {

	public SuggestionResponse(String text, Integer categoryId, String categoryName) {
		this(text, categoryId, categoryName, null);
	}
}
