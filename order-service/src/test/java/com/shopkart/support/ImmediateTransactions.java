package com.shopkart.support;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A TransactionTemplate for unit tests with mocked repositories: it runs each
 * callback straight away, with no database and therefore nothing to commit.
 * Whether the steps really commit separately is asserted against PostgreSQL in
 * the integration tests.
 */
public final class ImmediateTransactions {

	private ImmediateTransactions() {
	}

	public static TransactionTemplate template() {
		return new TransactionTemplate(new AbstractPlatformTransactionManager() {
			private static final long serialVersionUID = 1L;

			@Override
			protected Object doGetTransaction() {
				return new Object();
			}

			@Override
			protected void doBegin(Object transaction, TransactionDefinition definition) {
			}

			@Override
			protected void doCommit(DefaultTransactionStatus status) {
			}

			@Override
			protected void doRollback(DefaultTransactionStatus status) {
			}
		});
	}
}
