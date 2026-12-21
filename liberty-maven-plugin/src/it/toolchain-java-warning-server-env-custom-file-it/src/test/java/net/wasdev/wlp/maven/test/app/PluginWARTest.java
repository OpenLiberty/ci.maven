package net.wasdev.wlp.maven.test.app;

import java.net.MalformedURLException;
import java.net.URL;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static java.util.Optional.ofNullable;
import org.junit.Test;

import net.wasdev.wlp.maven.test.support.HttpUtils;

/**
 * 
 * Web application test case
 * 
 */

public class PluginWARTest {

    private String baseURL = "http://localhost:" + ofNullable(System.getenv("default_http_port")).orElse("9080") + "/";

    @Test
    public void testWAR() throws Exception {
        URL url = null;
        try {
            url = new URL(baseURL + "toolchain-java-warning-server-env-custom-file-it/index.jsp");
            String textToFind = "Successful installation of war";
            assertTrue("Failed to find expected text:" + textToFind, 
            		HttpUtils.findStringInUrl(url, textToFind));
        } catch (MalformedURLException e) {
            fail("Fail to access " + url + " caused by " + e.getMessage());
        }
    }
}
