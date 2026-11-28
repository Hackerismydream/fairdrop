package com.fairdrop.support;

import java.time.Duration;
import java.util.function.Supplier;

/** 轮询等待：消费者是异步写库的，测试要等它追上。 */
public final class Await {

    private Await() {
    }

    /** 每 100ms 取一次值，直到满足条件；超时抛 AssertionError，带上最后一次取到的值。 */
    public static <T> T until(Duration timeout, String what, Supplier<T> supplier,
                              java.util.function.Predicate<T> condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        T last = null;
        while (true) {
            last = supplier.get();
            if (condition.test(last)) {
                return last;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("等待超时（" + timeout.toSeconds() + "s）：" + what + "，最后一次的值：" + last);
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("等待被中断：" + what);
            }
        }
    }
}
