package ec.edu.espe.order.service.impl;

import java.util.UUID;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Serializes the mutations of one order inside this process. A mutation reads the order, calls the products
 * service and then writes, and it must not interleave with another mutation of the same order, otherwise the
 * "restore the previous quantities" compensation could overwrite the reservation of the other one. The locks are
 * striped, so unrelated orders rarely contend. With several instances of the service the optimistic version check
 * remains the only guard across processes.
 */
final class OrderLocks {

	private static final int STRIPES = 64;

	private final Lock[] locks = new Lock[STRIPES];

	OrderLocks() {
		for (int i = 0; i < STRIPES; i++) {
			locks[i] = new ReentrantLock();
		}
	}

	<T> T withLock(UUID orderId, Supplier<T> action) {
		Lock lock = locks[Math.floorMod(orderId.hashCode(), STRIPES)];
		lock.lock();
		try {
			return action.get();
		}
		finally {
			lock.unlock();
		}
	}

}
