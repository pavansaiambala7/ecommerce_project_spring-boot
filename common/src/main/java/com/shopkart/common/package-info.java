/**
 * Shared infrastructure for the servlet services: the response envelope,
 * exception mapping, request ids, REST security handlers and the outbox relay.
 *
 * <p>Nothing domain-shaped belongs here. A shared domain library would couple
 * the services back together at compile time, which is the coupling the split
 * exists to remove.
 */
package com.shopkart.common;
