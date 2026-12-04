/**
 * The only place that sees both sides of a service boundary.
 *
 * <p>Each module declares the interfaces it needs from others in its own
 * {@code client} package, shaped like the provider's internal REST API. While
 * everything still runs in one process, these adapters implement those
 * interfaces by calling the provider's services directly. Extracting a service
 * deletes its adapters and puts an HTTP client behind the same interface; no
 * caller changes.
 *
 * <p>Modules themselves never import another module's models or DAOs, which
 * {@code ModuleBoundaryTest} enforces.
 */
package com.shopkart.monolith.wiring;
