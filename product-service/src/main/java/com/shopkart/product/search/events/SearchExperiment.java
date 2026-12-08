package com.shopkart.product.search.events;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import com.shopkart.product.search.SearchProperties;

/**
 * One A/B test on search settings at a time, under
 * {@code app.search.experiment.*}:
 *
 * <pre>
 * app.search.experiment.name=sales-weight-0.1
 * app.search.experiment.treatment-percent=50
 * app.search.experiment.treatment.sales-weight=0.1
 * </pre>
 *
 * <p>No name, no experiment: every search is "control" with the configured
 * settings. With one, a shopper is assigned by a hash of the experiment name
 * and their user id (or, signed out, the browser's session id), so the same
 * shopper stays in the same arm across searches, and a new experiment
 * reshuffles everyone. The treatment arm runs with the configured settings
 * overridden by {@code treatment.*}, any SearchProperties setting by its
 * property name. Every search event records its arm, and the admin
 * search-health page compares them.
 */
@Component
@ConfigurationProperties("app.search.experiment")
public class SearchExperiment {

	public static final String CONTROL = "control";
	public static final String TREATMENT = "treatment";

	private String name = "";
	private int treatmentPercent = 50;
	private Map<String, String> treatment = new LinkedHashMap<>();

	public boolean running() {
		return name != null && !name.isBlank() && !treatment.isEmpty();
	}

	/** The arm for this shopper; always control when no experiment runs or there is no one to assign. */
	public String assign(String shopperKey) {
		if (!running() || shopperKey == null || shopperKey.isBlank()) {
			return CONTROL;
		}
		CRC32 crc = new CRC32();
		crc.update((name + ":" + shopperKey).getBytes(StandardCharsets.UTF_8));
		return crc.getValue() % 100 < treatmentPercent ? TREATMENT : CONTROL;
	}

	/** The settings a search in this arm runs with: a copy, so the shared settings are never touched. */
	public SearchProperties settingsFor(String arm, SearchProperties configured) {
		if (!TREATMENT.equals(arm)) {
			return configured;
		}
		SearchProperties copy = new SearchProperties();
		BeanUtils.copyProperties(configured, copy);
		BeanWrapperImpl bean = new BeanWrapperImpl(copy);
		treatment.forEach((key, value) -> bean.setPropertyValue(toProperty(key), value));
		return copy;
	}

	/** "sales-weight" (as written in application.properties) to "salesWeight". */
	static String toProperty(String key) {
		StringBuilder sb = new StringBuilder();
		boolean up = false;
		for (char c : key.toCharArray()) {
			if (c == '-') {
				up = true;
			} else {
				sb.append(up ? Character.toUpperCase(c) : c);
				up = false;
			}
		}
		return sb.toString();
	}

	/** The experiment's name with the arm, as stored on each search event: "sales-weight-0.1/treatment". */
	public String label(String arm) {
		return running() ? name + "/" + arm : arm;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public int getTreatmentPercent() {
		return treatmentPercent;
	}

	public void setTreatmentPercent(int treatmentPercent) {
		this.treatmentPercent = Math.max(0, Math.min(100, treatmentPercent));
	}

	public Map<String, String> getTreatment() {
		return treatment;
	}

	public void setTreatment(Map<String, String> treatment) {
		this.treatment = treatment;
	}
}
