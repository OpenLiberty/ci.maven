/*******************************************************************************
 * (c) Copyright IBM Corporation 2019.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *******************************************************************************/
package net.wasdev.wlp.test.servlet.it;

import static org.junit.Assert.*;
import static java.util.Optional.ofNullable;
import org.junit.BeforeClass;
import org.junit.Test;
import org.apache.http.HttpStatus;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;

public class EndpointTest {
    private static String URL;

    @BeforeClass
    public static void init() {
        URL = "http://localhost:" + ofNullable(System.getenv("default_http_port")).orElse("9080") + "/deploy-loose-config-it/servlet";
    }

    @Test
    public void testServlet() throws Exception {
        try (CloseableHttpClient client = HttpClients.createDefault()) {
            // The server can report ready before the application has started, and parallel IT groups
            // make that gap longer, so retry until the application answers (up to 60 seconds).
            int attempts = 0;
            while (true) {
                HttpGet method = new HttpGet(URL);
                try (CloseableHttpResponse response = client.execute(method)) {
                    if (response.getStatusLine().getStatusCode() == HttpStatus.SC_OK || ++attempts >= 60) {
                        assertEquals("HTTP GET failed", HttpStatus.SC_OK, response.getStatusLine().getStatusCode());
                        String responseBody = EntityUtils.toString(response.getEntity());
                        assertTrue("Unexpected response body", responseBody.contains("Hello! How are you today?"));
                        return;
                    }
                } catch (java.io.IOException e) {
                    if (++attempts >= 60) {
                        throw e;
                    }
                }
                Thread.sleep(1000);
            }
        }
    }
}
