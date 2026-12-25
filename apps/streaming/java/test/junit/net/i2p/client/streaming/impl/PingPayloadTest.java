package net.i2p.client.streaming.impl;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import net.i2p.I2PAppContext;
import net.i2p.client.I2PClientFactory;
import net.i2p.client.I2PSession;
import net.i2p.client.SendMessageOptions;
import net.i2p.client.streaming.IncomingConnectionFilter;
import net.i2p.crypto.SigType;
import net.i2p.data.DataHelper;
import net.i2p.data.PrivateKeyFile;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 *  Ping with a payload. No router required, see PingIT for one that does.
 */
public class PingPayloadTest {

    private I2PSession _session;
    private ConnectionManager _mgr;

    @Before
    public void setUp() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1024);
        I2PClientFactory.createClient().createDestination(out, SigType.EdDSA_SHA512_Ed25519);
        PrivateKeyFile pkf = new PrivateKeyFile(new ByteArrayInputStream(out.toByteArray()));
        _session = mock(I2PSession.class);
        when(_session.getMyDestination()).thenReturn(pkf.getDestination());
        when(_session.getPrivateKey()).thenReturn(pkf.getSigningPrivKey());
        _mgr = new ConnectionManager(I2PAppContext.getGlobalContext(), _session,
                                     new ConnectionOptions(), IncomingConnectionFilter.ALLOW);
        // send the ping back as a pong
        when(_session.sendMessage(any(), any(byte[].class), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                                  any(SendMessageOptions.class))).thenAnswer(inv -> {
            Packet ping = new Packet(_session);
            // the sender reuses the buffer
            byte[] buf = Arrays.copyOf(inv.<byte[]>getArgument(1), inv.<Integer>getArgument(3));
            ping.readPacket(buf, buf.length);
            _mgr.receivePong(ping.getSendStreamId(), ping.getPayload());
            return true;
        });
    }

    @After
    public void tearDown() {
        _mgr.shutdown();
    }

    private byte[] ping(byte[] payload) {
        return _mgr.ping(_session.getMyDestination(), 0, 0, 1000, payload);
    }

    @Test
    public void testPayload() {
        byte[] payload = DataHelper.getASCII("hello");
        assertArrayEquals(payload, ping(payload));
    }

    @Test
    public void testEmptyPayload() {
        assertArrayEquals(new byte[0], ping(new byte[0]));
    }
}
