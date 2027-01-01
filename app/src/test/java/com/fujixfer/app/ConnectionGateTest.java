package com.fujixfer.app;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class ConnectionGateTest {
    public static void main(String[] args) throws Exception {
        ConnectionGate gate = new ConnectionGate();
        long first = gate.acquire();
        assert first != 0 && gate.acquire() == 0;
        assert !gate.release(first);
        AtomicInteger winners = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        Thread[] closers = new Thread[12];
        for (int i = 0; i < closers.length; i++) {
            closers[i] = new Thread(() -> {
                try { go.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                if (gate.beginClose(first)) winners.incrementAndGet();
            });
            closers[i].start();
        }
        go.countDown();
        for (Thread t : closers) t.join();
        assert winners.get() == 1;
        assert gate.acquire() == 0;
        assert gate.release(first);
        long next = gate.acquire();
        assert next > first;
        assert !gate.beginClose(first) && !gate.release(first);
        assert gate.beginClose(next) && !gate.release(first);
        assert gate.acquire() == 0 && gate.release(next);
        System.out.println("ConnectionGateTest passed");
    }
}
