package net.i2p.router.transport.udp;

import org.junit.Before;
import org.junit.Test;

import net.i2p.data.Base64;
import net.i2p.data.router.RouterAddress;
import net.i2p.util.OrderedProperties;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/**
 * The MLKEM768 packet size floor depends on the address family.
 * A hostless introducer carries its family in the caps option.
 */
public class UDPTransportNegotiationTest {
    private UDPTransport transport;

    @Before
    public void setUp() {
        transport = mock(UDPTransport.class, CALLS_REAL_METHODS);
        doReturn(1500).when(transport).getSSU2MTU(anyBoolean());
    }

    @Test
    public void hostlessIntroducerUsesCapsForMtuFloor() {
        // 1328 is between the IPv4 (1318) and IPv6 (1338) MLKEM768 floors
        assertEquals(4, transport.getSSUVersion(address("4", "1328")));
        assertEquals(3, transport.getSSUVersion(address("6", "1328")));
    }

    @Test
    public void hostlessIntroducerUsesLocalIpv6Mtu() {
        doReturn(1280).when(transport).getSSU2MTU(true);
        assertEquals(4, transport.getSSUVersion(address("4", "1500")));
        assertEquals(3, transport.getSSUVersion(address("6", "1500")));
    }

    private static RouterAddress address(String caps, String mtu) {
        OrderedProperties props = new OrderedProperties();
        props.setProperty("v", "2");
        props.setProperty("pq", "4,3");
        props.setProperty("caps", caps);
        props.setProperty("itag0", "123");
        byte[] key = new byte[32];
        props.setProperty("i", Base64.encode(key));
        props.setProperty("s", Base64.encode(key));
        props.setProperty("mtu", mtu);
        return new RouterAddress("SSU2", props, 10);
    }
}
