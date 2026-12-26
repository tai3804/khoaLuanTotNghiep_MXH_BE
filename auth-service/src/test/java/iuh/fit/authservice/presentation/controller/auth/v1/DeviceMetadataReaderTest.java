package iuh.fit.authservice.presentation.controller.auth.v1;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceMetadataReaderTest {

    @Test
    void readsDeclaredInfoAndServerSideFields() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Device-Info", URLEncoder.encode(
                "{\"model\":\"Samsung SM-S918B\",\"os\":\"Android\",\"osVersion\":\"14\",\"screen\":\"412x915@2.6\"}", StandardCharsets.UTF_8));
        request.addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14)");
        request.addHeader("X-Client-Country", "VN");

        var m = DeviceMetadataReader.read(request);

        assertEquals("Samsung SM-S918B", m.deviceModel());
        assertEquals("Android", m.osName());
        assertEquals("14", m.osVersion());
        assertEquals("412x915@2.6", m.screenResolution());
        assertEquals("Mozilla/5.0 (Linux; Android 14)", m.userAgent());
        assertEquals("VN", m.country());
    }

    @Test
    void brokenHeaderIsIgnoredAndControlCharsAreStripped() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Device-Info", "%7Bnot-json");
        request.addHeader("User-Agent", "UA\r\nFAKE-LOG-LINE");

        var m = DeviceMetadataReader.read(request);

        assertNull(m.deviceModel());
        assertTrue(!m.userAgent().contains("\n") && !m.userAgent().contains("\r"));
    }

    @Test
    void longValuesAreCutToColumnSize() {
        assertEquals(120, DeviceMetadataReader.clean("x".repeat(500), 120).length());
    }
}
