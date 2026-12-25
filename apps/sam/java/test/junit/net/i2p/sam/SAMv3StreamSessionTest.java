package net.i2p.sam;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.Properties;

import net.i2p.client.streaming.I2PServerSocket;
import net.i2p.client.streaming.I2PSocket;
import net.i2p.client.streaming.I2PSocketManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 *  STREAM subsessions of a PRIMARY session. No router required.
 */
public class SAMv3StreamSessionTest {

    private static final String NICK = "SAMv3StreamSessionTest";

    private I2PServerSocket _i2pServer;
    private ServerSocket _client;
    private SAMv3StreamSession _session;

    @Before
    public void setUp() throws Exception {
        // shared by the primary session and all the subsessions
        _i2pServer = mock(I2PServerSocket.class);
        I2PSocketManager mgr = mock(I2PSocketManager.class);
        when(mgr.getServerSocket()).thenReturn(_i2pServer);
        Properties props = new Properties();
        SAMv3Handler.sSessionsHash.putDupDestOK(NICK, new SessionRecord("dest", props, null));
        _session = new SAMv3StreamSession(NICK, props, null, mgr, 0);
        // where the connections are forwarded to
        _client = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"));
        _client.setSoTimeout(2000);
    }

    @After
    public void tearDown() throws Exception {
        SAMv3Handler.sSessionsHash.del(NICK);
        _client.close();
    }

    private void startForwarding() throws Exception {
        Properties props = new Properties();
        props.setProperty("HOST", "127.0.0.1");
        props.setProperty("PORT", Integer.toString(_client.getLocalPort()));
        props.setProperty("SILENT", "true");
        _session.startForwardingIncoming(props, false);
    }

    private static I2PSocket mockSocket() throws Exception {
        I2PSocket rv = mock(I2PSocket.class);
        when(rv.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(rv.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        return rv;
    }

    /**
     *  Closing it would stop incoming connections for the other subsessions
     */
    @Test
    public void testStopForwardingLeavesSharedServerSocketOpen() throws Exception {
        startForwarding();
        _session.stopForwardingIncoming();
        verify(_i2pServer, never()).close();
    }

    /**
     *  A connection arriving later is for the next ACCEPT or FORWARD
     */
    @Test
    public void testStopForwardingStopsForwarder() throws Exception {
        startForwarding();
        assertTrue(_session.queueSocket(mockSocket()));
        _client.accept().close();
        // let the forwarder go back to waiting on the queue
        Thread.sleep(250);

        _session.stopForwardingIncoming();
        assertTrue(_session.queueSocket(mockSocket()));
        try {
            _client.accept().close();
            fail("forwarded after stop");
        } catch (SocketTimeoutException expected) {}

        startForwarding();
        _client.accept().close();
    }
}
