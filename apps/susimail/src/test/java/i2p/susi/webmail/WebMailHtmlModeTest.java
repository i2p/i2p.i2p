package i2p.susi.webmail;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class WebMailHtmlModeTest {
    @Test
    public void disabledHtmlCannotBeOverridden() {
        assertEquals(WebMail.HtmlMode.NONE, WebMail.determineHtmlMode(true, null, true, true));
        assertEquals(WebMail.HtmlMode.NONE, WebMail.determineHtmlMode(true, "1", true, true));
    }

    @Test
    public void supportedHtmlModeRespectsPreferencesAndOverrides() {
        assertEquals(WebMail.HtmlMode.PREFER, WebMail.determineHtmlMode(false, null, true, true));
        assertEquals(WebMail.HtmlMode.LINK, WebMail.determineHtmlMode(false, null, false, true));
        assertEquals(WebMail.HtmlMode.ALLOW, WebMail.determineHtmlMode(false, null, true, false));
        assertEquals(WebMail.HtmlMode.PREFER, WebMail.determineHtmlMode(false, "1", false, false));
        assertEquals(WebMail.HtmlMode.LINK, WebMail.determineHtmlMode(false, "0", true, true));
    }
}
