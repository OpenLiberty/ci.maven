package net.wasdev.wlp.maven.test.app;

import java.net.MalformedURLException;
import java.net.URL;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

import net.wasdev.wlp.maven.test.support.HttpUtils;

/**
 * 
 * Web application test case
 * 
 */

public class PluginWARTest {

    private String baseURL = "http://localhost:" + System.getenv().getOrDefault("default_http_port", "9080") + "/";

    @Test
    public void testWAR() throws Exception {
        URL url = null;
        // TEMPORARY DIAGNOSTIC (jenkins/PARALLEL_IT_PLAN.md): the failsafe output is redirected to a
        // file, so put what the test JVM sees on Windows into the assertion message.
        String diag = " [DIAG env default_http_port=" + System.getenv("default_http_port")
                + " default_https_port=" + System.getenv("default_https_port")
                + " default_debug_port=" + System.getenv("default_debug_port")
                + " MAVEN_ARGS=" + System.getenv("MAVEN_ARGS") + "]";
        try {
            url = new URL(baseURL + "appsdirectory-apps-configured-it/index.jsp");
            String textToFind = "Successful installation of war";
            assertTrue("Failed to find expected text:" + textToFind,
            		HttpUtils.findStringInUrl(url, textToFind));
        } catch (MalformedURLException e) {
            fail("Fail to access " + url + " caused by " + e.getMessage());
        } catch (java.io.IOException e) {
            throw new AssertionError("Fail to access " + url + diag, e);
        }
    }
}
