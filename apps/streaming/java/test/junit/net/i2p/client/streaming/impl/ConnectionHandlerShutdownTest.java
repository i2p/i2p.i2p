package net.i2p.client.streaming.impl;

import java.net.ConnectException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import net.i2p.I2PAppContext;
import net.i2p.client.streaming.RouterRestartException;
import net.i2p.data.Destination;
import net.i2p.util.SimpleTimer2;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ConnectionHandlerShutdownTest {
    @Test
    public void closeWakesAllAcceptors() throws Exception {
        shutdown(false, false);
    }

    @Test
    public void restartWakesAllAcceptors() throws Exception {
        shutdown(true, false);
    }

    @Test
    public void closeReasonSurvivesImmediateReopen() throws Exception {
        shutdown(false, true);
    }

    @Test
    public void restartReasonSurvivesImmediateReopen() throws Exception {
        shutdown(true, true);
    }

    @Test
    public void closeWakesTimedAcceptors() throws Exception {
        shutdown(false, false, 10_000);
    }

    private void shutdown(boolean restart, boolean reopen) throws Exception {
        shutdown(restart, reopen, 0);
    }

    private void shutdown(boolean restart, boolean reopen, long timeout) throws Exception {
        ConnectionHandler handler = handler(mock(ConnectionManager.class), mock(SimpleTimer2.class));
        handler.setActive(true);
        List<Waiter> waiters = new ArrayList<Waiter>();
        try {
            for (int i = 0; i < 8; i++) {
                Waiter waiter = new Waiter(handler, timeout);
                waiters.add(waiter);
                waiter.awaitBlocked();
            }
            // Keep waiters out until both lifecycle changes have completed.
            synchronized (handler) {
                if (restart)
                    handler.setRestartPending();
                else
                    handler.setActive(false);
                if (reopen)
                    handler.setActive(true);
            }
            for (Waiter waiter : waiters) {
                Throwable result = waiter.result.get(1, TimeUnit.SECONDS);
                assertTrue(String.valueOf(result), restart ? result instanceof RouterRestartException : result instanceof ConnectException);
            }
        } finally {
            handler.setActive(false);
            for (Waiter waiter : waiters)
                waiter.thread.interrupt();
        }
    }

    @Test
    public void newListeningPeriodCanAcceptConnections() throws Exception {
        ConnectionManager manager = mock(ConnectionManager.class);
        ConnectionHandler handler = handler(manager, mock(SimpleTimer2.class));
        handler.setActive(true);
        handler.setRestartPending();
        handler.setActive(true);
        Packet packet = mock(Packet.class);
        when(packet.isFlagSet(Packet.FLAG_SYNCHRONIZE)).thenReturn(true);
        when(packet.getOptionalFrom()).thenReturn(mock(Destination.class));
        Connection connection = mock(Connection.class);
        when(manager.receiveConnection(packet)).thenReturn(connection);
        try {
            handler.receiveNewSyn(packet);
            assertSame(connection, handler.accept(1000));
        } finally {
            handler.setActive(false);
        }
    }

    private static ConnectionHandler handler(ConnectionManager manager, SimpleTimer2 timer) {
        return new ConnectionHandler(I2PAppContext.getGlobalContext(), manager, timer);
    }

    private static class Waiter {
        final FutureTask<Throwable> result;
        final Thread thread;
        Waiter(ConnectionHandler handler, long timeout) {
            result = new FutureTask<Throwable>(() -> {
                try {
                    handler.accept(timeout);
                    return new AssertionError("accept returned a connection");
                } catch (Throwable result) {
                    return result;
                }
            });
            thread = new Thread(result, "accept-shutdown-test");
            thread.setDaemon(true);
            thread.start();
        }
        void awaitBlocked() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline) {
                if (thread.getState() == Thread.State.WAITING || thread.getState() == Thread.State.TIMED_WAITING)
                    return;
                if (result.isDone())
                    fail("accept stopped before shutdown: " + result.get());
                Thread.sleep(1);
            }
            fail("accept did not block");
        }
    }
}
