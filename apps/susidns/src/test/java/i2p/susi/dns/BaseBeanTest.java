package i2p.susi.dns;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BaseBeanTest {
    @Test
    public void serialMustMatchSessionToken() {
        BaseBean bean = new BaseBean();
        bean.lastSerial = "session-token";

        assertFalse(bean.isValidSerial());

        bean.setSerial("incorrect-token");
        assertFalse(bean.isValidSerial());

        bean.setSerial("session-token");
        assertTrue(bean.isValidSerial());
    }
}
