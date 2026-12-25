package net.i2p.sam;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Properties;

import net.i2p.I2PAppContext;
import net.i2p.client.I2PClientFactory;
import net.i2p.client.I2PSession;
import net.i2p.client.SendMessageOptions;
import net.i2p.client.datagram.Datagram2;
import net.i2p.client.naming.DummyNamingService;
import net.i2p.crypto.SigType;
import net.i2p.data.DataHelper;
import net.i2p.data.Destination;
import net.i2p.data.PrivateKeyFile;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

/**
 *  Sending DATAGRAM2. No router required.
 */
public class SAMDatagramSessionTest {

    private static final byte[] DATA = DataHelper.getASCII("hello");

    private I2PSession _from, _to;
    private SAMDatagramSession _session;

    /** so we can look up a b32 without a router */
    private static class Cache extends DummyNamingService {
        private Cache() { super(I2PAppContext.getGlobalContext()); }
        static void add(String name, Destination d) { putCache(name, d); }
    }

    /** a session with real keys, not connected */
    private static I2PSession mockSession() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1024);
        I2PClientFactory.createClient().createDestination(out, SigType.EdDSA_SHA512_Ed25519);
        PrivateKeyFile pkf = new PrivateKeyFile(new ByteArrayInputStream(out.toByteArray()));
        I2PSession rv = mock(I2PSession.class);
        when(rv.getMyDestination()).thenReturn(pkf.getDestination());
        when(rv.getPrivateKey()).thenReturn(pkf.getSigningPrivKey());
        return rv;
    }

    @Before
    public void setUp() throws Exception {
        _from = mockSession();
        _to = mockSession();
        _session = new SAMDatagramSession(_from, new Properties(), I2PSession.PROTO_DATAGRAM2, 0, null, 2);
    }

    /** check that the recipient accepts it, as the signature covers the recipient's hash */
    private void verifyDatagram(byte[] dgram) throws Exception {
        Datagram2 dg = Datagram2.load(I2PAppContext.getGlobalContext(), _to, dgram);
        assertEquals(_from.getMyDestination(), dg.getSender());
        assertArrayEquals(DATA, dg.getPayload());
    }

    private void send(String dest) throws Exception {
        _session.sendBytes(dest, DATA, 0, 1, 2);
        ArgumentCaptor<byte[]> dgram = ArgumentCaptor.forClass(byte[].class);
        verify(_from).sendMessage(eq(_to.getMyDestination()), dgram.capture(),
                                  eq(I2PSession.PROTO_DATAGRAM2), eq(1), eq(2));
        verifyDatagram(dgram.getValue());
    }

    @Test
    public void testSendToBase64() throws Exception {
        send(_to.getMyDestination().toBase64());
    }

    @Test
    public void testSendToBase32() throws Exception {
        String b32 = _to.getMyDestination().toBase32();
        Cache.add(b32, _to.getMyDestination());
        send(b32);
    }

    @Test
    public void testSendToHostname() throws Exception {
        Cache.add("samdatagramsessiontest.i2p", _to.getMyDestination());
        send("samdatagramsessiontest.i2p");
    }

    /** SEND_TAGS, TAG_THRESHOLD, EXPIRES, or SEND_LEASESET set */
    @Test
    public void testSendToBase32WithOptions() throws Exception {
        String b32 = _to.getMyDestination().toBase32();
        Cache.add(b32, _to.getMyDestination());
        _session.sendBytes(b32, DATA, 0, 1, 2, false, 0, 0, 0);
        ArgumentCaptor<byte[]> dgram = ArgumentCaptor.forClass(byte[].class);
        verify(_from).sendMessage(eq(_to.getMyDestination()), dgram.capture(), eq(0), anyInt(),
                                  eq(I2PSession.PROTO_DATAGRAM2), eq(1), eq(2), any(SendMessageOptions.class));
        verifyDatagram(dgram.getValue());
    }
}
