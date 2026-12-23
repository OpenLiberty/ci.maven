/*******************************************************************************
 * (c) Copyright IBM Corporation 2019, 2020.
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
package net.wasdev.wlp.test.dev.it;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;

import org.apache.http.HttpStatus;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;

import org.apache.commons.io.FileUtils;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

public class RunTest extends BaseDevTest {

   private static String URL;

   @BeforeClass
   public static void setUpBeforeClass() throws Exception {
      URL = "http://localhost:"+HTTP_PORT+"/dev-sample-proj-1.0-SNAPSHOT/servlet";
      setUpBeforeClass(null, false);
   }

   @Test
   public void endpointTest() throws Exception {
         try (CloseableHttpClient client = HttpClients.createDefault()) {
            HttpGet method = new HttpGet(URL);
            
            try (CloseableHttpResponse response = client.execute(method)) {
               int statusCode = response.getStatusLine().getStatusCode();

               assertEquals("HTTP GET failed", HttpStatus.SC_OK, statusCode);

               String responseBody = EntityUtils.toString(response.getEntity());

               assertTrue("Unexpected response body", responseBody.contains("hello world"));
               assertFalse(verifyLogMessageExists("SLF4J: Failed to load class", 2000));
               assertTrue(verifyLogMessageExists("SLF4J Logger is ready for messages.", 2000));
            }
         }
   }

   @AfterClass
   public static void cleanUpAfterClass() throws Exception {
      BaseDevTest.cleanUpAfterClass(false);
   }
}

