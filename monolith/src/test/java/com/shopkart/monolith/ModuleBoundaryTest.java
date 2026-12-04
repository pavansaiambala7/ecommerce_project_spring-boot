package com.shopkart.monolith;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import java.util.List;
import java.util.stream.Stream;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Keeps the four modules separable while they still share one process.
 *
 * <p>Nothing stops one module calling straight into another while they compile
 * together, and each such call is one more thing to unpick at extraction time.
 * These rules make that a failing build instead. A module reaches another only
 * through an interface in its own {@code client} package, implemented in
 * {@code com.shopkart.monolith.wiring}, which is the one place allowed to see
 * both sides. Tests are excluded: an integration test may legitimately set up
 * data in several modules.
 */
@AnalyzeClasses(packages = "com.shopkart", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleBoundaryTest {

	private static final List<String> MODULES = List.of("user", "product", "order", "payment");

	/**
	 * The authenticated principal every controller receives. It lives with User,
	 * which issues tokens, and stays shared until each service builds its own
	 * principal from the token in phase 2.
	 */
	private static final String SHARED_PRINCIPAL = "com.shopkart.user.security.AppUserDetails";

	// ---------------------------------------------- the rule the plan specifies

	@ArchTest
	static final ArchRule userUsesNoOtherModelsOrDaos = noOtherModelsOrDaos("user");
	@ArchTest
	static final ArchRule productUsesNoOtherModelsOrDaos = noOtherModelsOrDaos("product");
	@ArchTest
	static final ArchRule orderUsesNoOtherModelsOrDaos = noOtherModelsOrDaos("order");
	@ArchTest
	static final ArchRule paymentUsesNoOtherModelsOrDaos = noOtherModelsOrDaos("payment");

	// ------------------------- broader: nothing of another module, bar the principal

	@ArchTest
	static final ArchRule userReachesOthersOnlyThroughClients = nothingOfOtherModules("user");
	@ArchTest
	static final ArchRule productReachesOthersOnlyThroughClients = nothingOfOtherModules("product");
	@ArchTest
	static final ArchRule orderReachesOthersOnlyThroughClients = nothingOfOtherModules("order");
	@ArchTest
	static final ArchRule paymentReachesOthersOnlyThroughClients = nothingOfOtherModules("payment");

	private static ArchRule noOtherModelsOrDaos(String module) {
		String[] forbidden = others(module)
				.flatMap(other -> Stream.of("com.shopkart." + other + ".model..", "com.shopkart." + other + ".dao.."))
				.toArray(String[]::new);
		return noClasses().that().resideInAPackage("com.shopkart." + module + "..")
				.should().dependOnClassesThat().resideInAnyPackage(forbidden)
				.because("another service's entities and repositories are its private storage; "
						+ "reaching them here is a database join that cannot survive the split");
	}

	private static ArchRule nothingOfOtherModules(String module) {
		List<String> forbidden = others(module).map(other -> "com.shopkart." + other).toList();
		return noClasses().that().resideInAPackage("com.shopkart." + module + "..")
				.should().dependOnClassesThat(
						com.tngtech.archunit.base.DescribedPredicate.describe("belong to another module",
								(com.tngtech.archunit.core.domain.JavaClass target) -> forbidden.stream()
										.anyMatch(base -> target.getPackageName().equals(base)
												|| target.getPackageName().startsWith(base + "."))
										&& !target.getName().equals(SHARED_PRINCIPAL)))
				.because("a module reaches another only through an interface in its own client "
						+ "package, so that the call can become HTTP without the caller changing");
	}

	private static Stream<String> others(String module) {
		return MODULES.stream().filter(other -> !other.equals(module));
	}
}
