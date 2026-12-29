package app.morphe.extension.instagram.diagnostics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {35}, manifest = Config.NONE)
public class MelonekoDiagnosticsTest {
    @Test
    public void redactStripsSensitiveFieldsAndPreservesContext() {
        String raw = "user=alice@example.com url=https://i.instagram.com/api/v1/feed?max_id=123&token=abc "
                + "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc cookie=sessionid=xyz987 userId=12345678901 count=42";
        String out = MelonekoDiagnostics.redact(raw);

        assertFalse("email leaked: " + out, out.contains("alice@example.com"));
        assertTrue(out.contains("<email>"));

        assertFalse("query string leaked: " + out, out.contains("token=abc"));
        assertTrue(out.contains("https://i.instagram.com/api/v1/feed?<redacted>"));

        assertFalse("auth secret leaked: " + out, out.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertTrue(out.contains("Authorization=<redacted>"));

        assertFalse("cookie leaked: " + out, out.contains("sessionid=xyz987"));
        assertTrue(out.contains("cookie=<redacted>"));

        assertFalse("long id leaked: " + out, out.contains("12345678901"));
        assertTrue(out.contains("userId=<id>"));

        assertTrue("short metric should remain: " + out, out.contains("count=42"));
    }

    @Test
    public void redactHandlesNullAndEmpty() {
        assertEquals("", MelonekoDiagnostics.redact(null));
        assertEquals("", MelonekoDiagnostics.redact(""));
    }
}
