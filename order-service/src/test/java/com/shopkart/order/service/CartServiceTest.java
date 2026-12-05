package com.shopkart.order.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.springframework.transaction.support.TransactionTemplate;
import com.shopkart.support.ImmediateTransactions;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.shopkart.common.exception.BusinessRuleException;
import com.shopkart.common.exception.ResourceNotFoundException;
import com.shopkart.order.client.ProductCatalog;
import com.shopkart.order.client.ProductCatalog.ProductSummary;
import com.shopkart.order.client.UserDirectory;
import com.shopkart.order.client.UserDirectory.DeliveryAddress;
import com.shopkart.order.client.UserDirectory.UserSummary;
import com.shopkart.order.dao.cartDao;
import com.shopkart.order.dao.cartProductDao;
import com.shopkart.order.model.Cart;
import com.shopkart.order.model.CartProduct;
import com.shopkart.order.model.Order;

/**
 * Cart behaviour with Product and User behind their client interfaces, which is
 * how the cart reaches them once those are separate services.
 */
@ExtendWith(MockitoExtension.class)
class CartServiceTest {

	private static final int USER_ID = 5;

	@Mock
	private cartDao cartDao;

	@Mock
	private cartProductDao cartProductDao;

	@Mock
	private ProductCatalog productCatalog;

	@Mock
	private UserDirectory userDirectory;

	@Mock
	private OrderService orderService;

	/** Runs each step at once; that the steps commit separately is checked against PostgreSQL. */
	@Spy
	private TransactionTemplate transactions = ImmediateTransactions.template();

	@InjectMocks
	private cartService cartService;

	private Cart cart;
	private ProductSummary product;

	@BeforeEach
	void setUp() {
		cart = new Cart(USER_ID);
		cart.setId(11);
		product = apple(new BigDecimal("2.50"));
	}

	private static ProductSummary apple(BigDecimal price) {
		return new ProductSummary(3, "Apple", price, null, "https://img/apple.webp", 10);
	}

	@Test
	void getOrCreateCart_shouldCreateWhenAbsent() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.empty());
		when(userDirectory.findUsers(List.of(USER_ID)))
				.thenReturn(List.of(new UserSummary(USER_ID, "shopper", "shopper@example.com")));
		when(cartDao.save(any(Cart.class))).thenAnswer(i -> i.getArgument(0));

		Cart result = cartService.getOrCreateCart(USER_ID);

		assertEquals(USER_ID, result.getCustomerId());
	}

	@Test
	void addItem_shouldCreateNewLine() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(productCatalog.findProducts(List.of(3))).thenReturn(List.of(product));
		when(cartProductDao.findByCartIdAndProductId(11, 3)).thenReturn(Optional.empty());
		when(cartProductDao.save(any(CartProduct.class))).thenAnswer(i -> i.getArgument(0));

		CartProduct result = cartService.addItem(USER_ID, 3, 2);

		assertEquals(2, result.getQuantity());
	}

	/** Adding the same product twice accumulates rather than duplicating a row. */
	@Test
	void addItem_shouldAccumulateOntoExistingLine() {
		CartProduct existing = new CartProduct(cart, 3, 2);
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(productCatalog.findProducts(List.of(3))).thenReturn(List.of(product));
		when(cartProductDao.findByCartIdAndProductId(11, 3)).thenReturn(Optional.of(existing));
		when(cartProductDao.save(any(CartProduct.class))).thenAnswer(i -> i.getArgument(0));

		CartProduct result = cartService.addItem(USER_ID, 3, 3);

		assertEquals(5, result.getQuantity());
	}

	@Test
	void addItem_shouldRejectQuantityBeyondStock() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(productCatalog.findProducts(List.of(3))).thenReturn(List.of(product));
		when(cartProductDao.findByCartIdAndProductId(11, 3)).thenReturn(Optional.empty());

		assertThrows(BusinessRuleException.class, () -> cartService.addItem(USER_ID, 3, 99));

		verify(cartProductDao, never()).save(any(CartProduct.class));
	}

	/** An unknown product is a 404, as it was when the cart looked it up itself. */
	@Test
	void addItem_shouldRejectAnUnknownProduct() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(productCatalog.findProducts(List.of(3))).thenReturn(List.of());

		assertThrows(ResourceNotFoundException.class, () -> cartService.addItem(USER_ID, 3, 1));

		verify(cartProductDao, never()).save(any(CartProduct.class));
	}

	@Test
	void addItem_shouldRejectNonPositiveQuantity() {
		assertThrows(BusinessRuleException.class, () -> cartService.addItem(USER_ID, 3, 0));
	}

	@Test
	void updateQuantity_shouldRejectZero() {
		assertThrows(BusinessRuleException.class, () -> cartService.updateQuantity(USER_ID, 3, 0));
	}

	@Test
	void updateQuantity_shouldThrowWhenProductNotInCart() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(cartProductDao.findByCartIdAndProductId(11, 3)).thenReturn(Optional.empty());

		assertThrows(ResourceNotFoundException.class, () -> cartService.updateQuantity(USER_ID, 3, 2));
	}

	/**
	 * Was {@code getTotal_shouldSumLineTotalsExactly}. The cart total is now
	 * computed where the live prices are read - the cart view - and the
	 * standalone getTotal had no caller, so the same check moves there: three at
	 * 0.10 must total exactly 0.30, not a binary-floating-point approximation.
	 */
	@Test
	void view_shouldSumLineTotalsExactly() {
		cart.getItems().add(new CartProduct(cart, 3, 3));
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(productCatalog.findProducts(List.of(3))).thenReturn(List.of(apple(new BigDecimal("0.10"))));

		assertEquals(0, new BigDecimal("0.30").compareTo(cartService.view(USER_ID).getTotal()));
	}

	private DeliveryAddress homeAddress() {
		return new DeliveryAddress("Asha Rao", "9876543210", "12, MG Road", null, null,
				"Bengaluru", "Karnataka", "560001");
	}

	@Test
	void checkout_shouldRejectAnEmptyCart() {
		when(userDirectory.requireAddress(USER_ID, 4)).thenReturn(homeAddress());
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));

		assertThrows(BusinessRuleException.class, () -> cartService.checkout(USER_ID, 4));

		verify(orderService, never()).createOrder(anyInt(), anyList(), any());
	}

	@Test
	void checkout_shouldCreateAnOrderShippedToTheChosenAddressAndEmptyTheCart() {
		cart.getItems().add(new CartProduct(cart, 3, 2));
		Order order = new Order();
		order.setId(77);

		when(userDirectory.requireAddress(USER_ID, 4)).thenReturn(homeAddress());
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.of(cart));
		when(orderService.createOrder(anyInt(), anyList(), any())).thenReturn(order);

		Order result = cartService.checkout(USER_ID, 4);

		assertEquals(77, result.getId());
		assertTrue(cart.getItems().isEmpty(), "checkout empties the cart");
		verify(orderService).createOrder(anyInt(), anyList(),
				org.mockito.ArgumentMatchers.argThat(s -> "560001".equals(s.getPincode())
						&& "12, MG Road".equals(s.getLine1())));
	}

	@Test
	void checkout_shouldRefuseAnAddressTheCallerDoesNotOwnBeforeTouchingTheCart() {
		when(userDirectory.requireAddress(USER_ID, 999))
				.thenThrow(ResourceNotFoundException.of("Address", 999));

		assertThrows(ResourceNotFoundException.class, () -> cartService.checkout(USER_ID, 999));

		verify(cartDao, never()).findByCustomerId(anyInt());
		verify(orderService, never()).createOrder(anyInt(), anyList(), any());
	}

	@Test
	void getItems_shouldReturnEmptyWhenNoCartExists() {
		when(cartDao.findByCustomerId(USER_ID)).thenReturn(Optional.empty());

		assertEquals(List.of(), cartService.getItems(USER_ID));
	}
}
