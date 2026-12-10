package org.klomp.snark.bencode;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

public class BDecoderTest {

    @Test
    public void decodesByteString() throws Throwable {
        BEValue value = BDecoder.bdecode(new ByteArrayInputStream("3:abc".getBytes(StandardCharsets.US_ASCII)));
        assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII), value.getBytes());
    }

    @Test(expected = InvalidBEncodingException.class)
    public void rejectsByteStringAboveMaximum() throws Throwable {
        BDecoder.bdecode(new ByteArrayInputStream("2097153:".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test(expected = InvalidBEncodingException.class)
    public void rejectsOverflowingByteStringLength() throws Throwable {
        BDecoder.bdecode(new ByteArrayInputStream("2147483648:".getBytes(StandardCharsets.US_ASCII)));
    }
}
