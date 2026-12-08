package com.shopkart.product.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.security.CurrentUser;
import com.shopkart.product.search.events.SearchEventService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * What shoppers do with search results, reported by the storefront, and the
 * admin page that reads it back.
 *
 * <p>{@code POST /api/search/events} is public, because signed-out shoppers
 * search too, and batched: the storefront sends what it collected in one
 * request. It is limited three ways: the gateway's rate limit, at most
 * {@link #MAX_BATCH} events per request, and only events whose search id
 * belongs to a real search are kept (SearchEventService).
 */
@RestController
public class SearchEventApiController {

	static final int MAX_BATCH = 50;

	public record ClientEvent(@NotNull UUID searchId,
			@NotNull @Pattern(regexp = "click|add_to_cart|checkout") String type,
			@Positive int productId, @Min(0) @Max(10_000) Integer position) {
	}

	public record EventBatch(@Size(max = 64) String session, @NotNull @Size(max = MAX_BATCH) List<@Valid ClientEvent> events) {
	}

	private final SearchEventService events;

	public SearchEventApiController(SearchEventService events) {
		this.events = events;
	}

	@PostMapping("/api/search/events")
	public ResponseEntity<ApiResponse<Void>> record(@Valid @RequestBody EventBatch batch,
			@AuthenticationPrincipal CurrentUser principal) {
		Integer userId = principal == null ? null : principal.id();
		for (ClientEvent e : batch.events()) {
			events.client(e.searchId(), e.type(), userId, batch.session(), e.productId(), e.position());
		}
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Recorded", null));
	}

	/** The admin search-health page: rates and latency per A/B arm, and what found nothing. */
	@GetMapping("/api/admin/search/health")
	@PreAuthorize("hasRole('ADMIN')")
	public ResponseEntity<ApiResponse<Map<String, Object>>> health(@RequestParam(defaultValue = "24") int hours) {
		if (hours < 1 || hours > 24 * 180) {
			throw new BusinessRuleException("hours must be between 1 and " + 24 * 180 + ".");
		}
		return ResponseEntity.ok(ApiResponse.success(events.health(hours)));
	}
}
