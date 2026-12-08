import { api } from './client';

// What shoppers do with search results, reported to /api/search/events so
// search can be measured on real traffic: a click on a result, an add to cart,
// a checkout. Batched - one request every few seconds at most - and best
// effort: a lost event never affects the shopper.

const FLUSH_MS = 3000;
const MAX_BATCH = 50; // the server's limit per request
const SESSION_KEY = 'shopkart.searchSession';
const ATTRIBUTION_KEY = 'shopkart.searchAttribution';

let queue = [];
let timer = null;

/**
 * A random id for this browser, so searches and clicks from one visit can be
 * tied together and an A/B arm stays the same between searches. Not a login,
 * and nothing identifying is in it. Storage can be unavailable (private
 * windows, blocked site data); then a per-page id is used instead.
 */
let pageSession = null;
export function searchSession() {
  try {
    let id = window.localStorage.getItem(SESSION_KEY);
    if (!id) {
      id = newId();
      window.localStorage.setItem(SESSION_KEY, id);
    }
    return id;
  } catch {
    pageSession = pageSession ?? newId();
    return pageSession;
  }
}

function newId() {
  return window.crypto?.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

/**
 * Remembers which search led to a product, for this tab only, so an add to
 * cart or a checkout made later from the product page is credited to it.
 */
function remember(productId, searchId) {
  try {
    const map = JSON.parse(window.sessionStorage.getItem(ATTRIBUTION_KEY) ?? '{}');
    map[productId] = searchId;
    window.sessionStorage.setItem(ATTRIBUTION_KEY, JSON.stringify(map));
  } catch {
    /* Attribution is a measurement nicety. */
  }
}

function searchFor(productId) {
  try {
    return JSON.parse(window.sessionStorage.getItem(ATTRIBUTION_KEY) ?? '{}')[productId] ?? null;
  } catch {
    return null;
  }
}

function enqueue(event) {
  queue.push(event);
  if (queue.length >= MAX_BATCH) flush();
  else if (!timer) timer = setTimeout(flush, FLUSH_MS);
}

export function flush() {
  clearTimeout(timer);
  timer = null;
  if (queue.length === 0) return;
  const events = queue.slice(0, MAX_BATCH);
  queue = queue.slice(MAX_BATCH);
  api
    .post('/api/search/events', { session: searchSession(), events }, { retryOn401: true })
    .catch(() => {
      /* Best effort. */
    });
  if (queue.length) timer = setTimeout(flush, FLUSH_MS);
}

/** A result was opened. position is 0-based across pages. */
export function trackClick(searchId, productId, position) {
  if (!searchId) return;
  remember(productId, searchId);
  enqueue({ searchId, type: 'click', productId, position });
}

/** Added to cart: from a results page (searchId given) or later, from a product a search led to. */
export function trackAddToCart(productId, searchId = searchFor(productId)) {
  if (!searchId) return;
  remember(productId, searchId);
  enqueue({ searchId, type: 'add_to_cart', productId });
}

/** An order was placed: one event per item that a search led to. */
export function trackCheckout(productIds) {
  productIds.forEach((productId) => {
    const searchId = searchFor(productId);
    if (searchId) enqueue({ searchId, type: 'checkout', productId });
  });
  flush();
}

if (typeof window !== 'undefined') {
  // Leaving the page: send what is queued rather than lose it.
  window.addEventListener('pagehide', flush);
}
