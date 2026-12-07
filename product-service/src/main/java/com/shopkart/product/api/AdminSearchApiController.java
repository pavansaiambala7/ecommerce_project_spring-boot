package com.shopkart.product.api;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shopkart.common.api.ApiResponse;
import com.shopkart.product.search.understanding.QueryUnderstanding;
import com.shopkart.product.search.understanding.SynonymService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/**
 * Search tuning for administrators: the synonym list.
 *
 * <pre>
 * curl -X POST http://host/api/admin/search/synonyms -H "Authorization: Bearer $TOKEN" \
 *      -H "Content-Type: application/json" \
 *      -d '{"term":"chappal","synonyms":["sandals","slippers"],"twoWay":false}'
 * </pre>
 *
 * A change applies to the next search: the synonym list is reloaded, and so is
 * the spelling vocabulary, which must not "correct" a newly added term.
 */
@RestController
@RequestMapping("/api/admin/search/synonyms")
@PreAuthorize("hasRole('ADMIN')")
public class AdminSearchApiController {

	public record SynonymRequest(@NotBlank @Size(max = 80) String term,
			@NotEmpty @Size(max = 20) List<@NotBlank @Size(max = 80) String> synonyms, boolean twoWay) {
	}

	private final SynonymService synonyms;
	private final QueryUnderstanding understanding;

	public AdminSearchApiController(SynonymService synonyms, QueryUnderstanding understanding) {
		this.synonyms = synonyms;
		this.understanding = understanding;
	}

	@GetMapping
	public ResponseEntity<ApiResponse<List<SynonymService.Synonym>>> list() {
		return ResponseEntity.ok(ApiResponse.success(synonyms.list()));
	}

	/** Adds equivalents for a term; a pair that already exists has its direction updated. */
	@PostMapping
	public ResponseEntity<ApiResponse<List<SynonymService.Synonym>>> add(@Valid @RequestBody SynonymRequest request) {
		List<SynonymService.Synonym> saved = synonyms.add(request.term(), request.synonyms(), request.twoWay());
		understanding.refresh();
		return ResponseEntity.ok(ApiResponse.success("Synonyms saved", saved));
	}

	@DeleteMapping
	public ResponseEntity<ApiResponse<Integer>> remove(@RequestParam String term, @RequestParam String synonym) {
		int removed = synonyms.remove(term, synonym);
		understanding.refresh();
		return ResponseEntity.ok(ApiResponse.success(removed == 0 ? "No such synonym" : "Synonym removed", removed));
	}
}
