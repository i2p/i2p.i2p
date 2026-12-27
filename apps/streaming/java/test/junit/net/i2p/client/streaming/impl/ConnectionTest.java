package net.i2p.client.streaming.impl;

import static org.hamcrest.Matchers.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import net.i2p.I2PAppContext;
import net.i2p.client.I2PSession;
import net.i2p.data.ByteArray;
import net.i2p.util.SimpleTimer2;

import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

public class ConnectionTest {

    @Rule
    public MockitoRule rule = MockitoJUnit.rule();

    @Mock private ConnectionManager manager;
    @Mock private I2PSession session;
    @Mock private SchedulerChooser chooser;
    @Mock private SimpleTimer2 timer;
    @Mock private PacketQueue queue;
    @Mock private ConnectionPacketHandler handler;
    @Mock private ConnectionOptions opts;

    @Test
    public void test() {
        //Connection conn = new Connection(I2PAppContext.getGlobalContext(), manager, session, chooser, timer, queue, handler, opts, false);
    }

    /**
     *  Resends while choked must not count toward the max,
     *  or we will disconnect when the far end stops reading for a while
     */
    @Test
    public void testChokedResends() {
        I2PAppContext ctx = I2PAppContext.getGlobalContext();
        Connection conn = new Connection(ctx, manager, session, chooser, ctx.simpleTimer2(),
                                         queue, handler, new ConnectionOptions(), false);
        PacketLocal packet = new PacketLocal(ctx, null, conn);
        packet.setSequenceNum(1);
        packet.setPayload(new ByteArray(new byte[10]));
        packet.setFlag(Packet.FLAG_DELAY_REQUESTED);
        conn.sendPacket(packet);
        for (int i = 0; i < 20; i++) {
            packet.incrementSends();
            conn.setChoked(true);
        }
        assertThat(packet.getNumSends(), is(2));
        // start over after the unchoke
        packet.incrementSends();
        conn.setChoked(false);
        assertThat(packet.getNumSends(), is(2));
        // now they count again
        for (int i = 0; i < 5; i++) {
            packet.incrementSends();
            conn.setChoked(false);
        }
        assertThat(packet.getNumSends(), is(7));
    }
}
