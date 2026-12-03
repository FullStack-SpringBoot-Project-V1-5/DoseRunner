import java.lang.reflect.Proxy;
import jakarta.jms.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

public class C019ProbeSafety {
    static void timeout(BooleanSupplier condition, int seconds) throws Exception {
        try {
            C019Probe.await(condition, seconds, "safety predicate");
        } catch (AssertionError expected) {
            if (expected.getMessage().startsWith("Timed out:")) return;
            throw expected;
        }
        throw new AssertionError("Late/expired polling accepted");
    }

    static boolean late(boolean value) {
        long end = System.nanoTime() + 1_100_000_000L;
        while (System.nanoTime() < end) LockSupport.parkNanos(Math.max(0, end - System.nanoTime()));
        return value;
    }

    static MessageConsumer consumer(AtomicInteger calls, boolean slow) {
        Message message = (Message) Proxy.newProxyInstance(Message.class.getClassLoader(), new Class<?>[]{Message.class},
            (proxy, method, args) -> method.getName().equals("getJMSDeliveryMode") ? DeliveryMode.PERSISTENT : null);
        return (MessageConsumer) Proxy.newProxyInstance(MessageConsumer.class.getClassLoader(), new Class<?>[]{MessageConsumer.class},
            (proxy, method, args) -> { calls.incrementAndGet(); if (slow) late(true); return message; });
    }

    public static void main(String[] args) throws Exception {
        C019Probe.await(() -> true, 1, "immediate success");
        var calls = new AtomicInteger();
        timeout(() -> { calls.incrementAndGet(); return true; }, 0);
        C019Probe.check(calls.get() == 0, "Expired polling evaluated predicate");
        timeout(() -> late(true), 1);
        timeout(() -> late(false), 1);
        C019Probe.receive(consumer(calls, false), 1);
        calls.set(0);
        try {
            C019Probe.receive(consumer(calls, false), 0);
            throw new AssertionError("Expired receive accepted");
        } catch (AssertionError expected) {
            C019Probe.check(expected.getMessage().equals("Receive deadline expired") && calls.get() == 0,
                "Expired receive invoked consumer");
        }
        try {
            C019Probe.receive(consumer(calls, true), 1);
            throw new AssertionError("Late receive accepted");
        } catch (AssertionError expected) {
            C019Probe.check(expected.getMessage().equals("Message receive exceeded bound"), "Late receive returned successfully");
        }
        System.out.println("C019 Java polling/receive safety: 7 checks passed; zero failures");
    }
}
