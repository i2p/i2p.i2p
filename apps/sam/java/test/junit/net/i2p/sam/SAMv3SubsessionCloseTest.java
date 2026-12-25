package net.i2p.sam;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.net.ConnectException;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import net.i2p.client.streaming.I2PServerSocket;
import net.i2p.client.streaming.I2PSocketManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 *  Closing a STREAM subsession of a PRIMARY session. No router required.
 */
public class SAMv3SubsessionCloseTest {

    private static final String NICK = "SAMv3SubsessionCloseTest";

    private SAMv3StreamSession _session;

    @Before
    public void setUp() throws Exception {
        I2PSocketManager mgr = mock(I2PSocketManager.class);
        when(mgr.getServerSocket()).thenReturn(mock(I2PServerSocket.class));
        Properties props = new Properties();
        SAMv3Handler.sSessionsHash.putDupDestOK(NICK, new SessionRecord("dest", props, null));
        _session = new SAMv3StreamSession(NICK, props, null, mgr, 0);
    }

    @After
    public void tearDown() {
        SAMv3Handler.sSessionsHash.del(NICK);
    }

    /** as in PrimarySession.remove() and close() */
    private void remove() {
        SAMv3Handler.sSessionsHash.del(NICK);
        _session.close();
    }

    @Test
    public void testCloseEndsPendingAccepts() throws Exception {
        FutureTask<?>[] accepts = new FutureTask<?>[3];
        for (int i = 0; i < accepts.length; i++) {
            accepts[i] = new FutureTask<Void>(() -> {
                _session.accept(null, false);
                return null;
            });
            Thread t = new Thread(accepts[i], "accept " + i);
            t.setDaemon(true);
            t.start();
        }
        // let them all wait on the queue
        Thread.sleep(250);
        remove();
        for (int i = 0; i < accepts.length; i++) {
            try {
                accepts[i].get(10, TimeUnit.SECONDS);
                fail("accepted after close");
            } catch (ExecutionException e) {
                // same as for a standalone session
                assertEquals(ConnectException.class, e.getCause().getClass());
            } catch (TimeoutException e) {
                fail("ACCEPT still pending after close");
            }
        }
    }

    @Test
    public void testCloseEndsForwarding() throws Exception {
        Properties props = new Properties();
        props.setProperty("HOST", "127.0.0.1");
        props.setProperty("PORT", "9");
        _session.startForwardingIncoming(props, false);
        assertNotNull(_session.getSocketServer());
        remove();
        assertNull(_session.getSocketServer());
    }
}
