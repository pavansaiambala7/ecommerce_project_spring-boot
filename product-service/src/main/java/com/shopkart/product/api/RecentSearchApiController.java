package com.shopkart.product.api;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.common.security.CurrentUser;
import com.shopkart.product.search.suggest.RecentSearches;

/**
 * The signed-in shopper's own recent searches, shown when the search box is
 * focused while empty, and the button that forgets them. Every path here needs
 * a signed-in user (the security configuration's default), and each user only
 * ever reaches their own list: the id comes from the token, never the request.
 */
@RestController
@RequestMapping("/api/search/recent")
public class RecentSearchApiController {

	private final RecentSearches recentSearches;

	public RecentSearchApiController(RecentSearches recentSearches) {
		this.recentSearches = recentSearches;
	}

	@GetMapping
	public ResponseEntity<ApiResponse<List<String>>> list(@AuthenticationPrincipal CurrentUser principal) {
		return ResponseEntity.ok(ApiResponse.success(recentSearches.list(principal.id())));
	}

	@DeleteMapping
	public ResponseEntity<ApiResponse<Void>> clear(@AuthenticationPrincipal CurrentUser principal) {
		recentSearches.clear(principal.id());
		return ResponseEntity.ok(ApiResponse.success("Recent searches cleared", null));
	}
}
