package net.i2p.client.streaming.impl;

import java.io.ByteArrayOutputStream;

import junit.framework.TestCase;

import org.junit.Before;
import org.junit.Test;

import net.i2p.I2PAppContext;
import net.i2p.data.Base64;
import net.i2p.util.SimpleTimer2;

public class MessageOutputStreamTest extends TestCase {
    private I2PAppContext _context;
    private SimpleTimer2 _st2;

    @Before
    public void setUp() {
        _context = I2PAppContext.getGlobalContext();
        _st2 = _context.simpleTimer2();
    }

    @Test
    public void test() throws Exception {
        Receiver receiver = new Receiver();
        MessageOutputStream out = new MessageOutputStream(_context, _st2, receiver, 100, 100);
        byte buf[] = new byte[128*1024];
        _context.random().nextBytes(buf);
        out.write(buf);
        out.flush();
        byte read[] = receiver.getData();
        int firstOff = -1;
        for (int k = 0; k < buf.length; k++) {
            if (buf[k] != read[k]) {
                firstOff = k;
                break;
            }
        }
        assertTrue(
                "read does not match (first off = " + firstOff + "): \n"
                        + Base64.encode(buf) + "\n" 
                        + Base64.encode(read)
                        ,
                        firstOff < 0);
    }

    /**
     *  The receiver must be called even if there's nothing to flush, or it won't send a CLOSE
     */
    @Test
    public void testCloseInternalNoData() throws Exception {
        Receiver receiver = new Receiver();
        MessageOutputStream out = new MessageOutputStream(_context, _st2, receiver, 100, 100);
        out.write(new byte[10]);
        out.flush();
        int writes = receiver.getWrites();
        out.closeInternal();
        assertEquals(writes + 1, receiver.getWrites());
        assertEquals(10, receiver.getData().length);
        // only once
        out.closeInternal();
        assertEquals(writes + 1, receiver.getWrites());
    }

    @Test
    public void testCloseInternalWithData() throws Exception {
        Receiver receiver = new Receiver();
        // no passive flush
        MessageOutputStream out = new MessageOutputStream(_context, _st2, receiver, 100, 60*1000);
        out.write(new byte[10]);
        assertEquals(0, receiver.getWrites());
        out.closeInternal();
        assertEquals(1, receiver.getWrites());
        assertEquals(10, receiver.getData().length);
    }

    private class Receiver implements MessageOutputStream.DataReceiver {
        private ByteArrayOutputStream _data;
        private int _writes;
        public Receiver() {
            _data = new ByteArrayOutputStream();
        }
        public MessageOutputStream.WriteStatus writeData(byte[] buf, int off, int size) {
            _data.write(buf, off, size);
            _writes++;
            return new DummyWriteStatus();
        }
        public boolean writeInProcess() { return false; }
        public byte[] getData() { return _data.toByteArray(); }
        public int getWrites() { return _writes; }
    }

    private static class DummyWriteStatus implements MessageOutputStream.WriteStatus {        
        public void waitForAccept(int maxWaitMs) {}
        public void waitForCompletion(int maxWaitMs) {}
        public boolean writeAccepted() { return true; }
        public boolean writeFailed() { return false; }
        public boolean writeSuccessful() { return true; }
    }
}
