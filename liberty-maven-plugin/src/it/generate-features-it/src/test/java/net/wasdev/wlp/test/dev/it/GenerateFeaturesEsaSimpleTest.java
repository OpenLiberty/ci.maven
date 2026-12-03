/*******************************************************************************
 * (c) Copyright IBM Corporation 2022, 2026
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

import static org.junit.Assert.*;
import static io.openliberty.tools.common.plugins.util.FeatureGeneratorUtil.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import io.openliberty.tools.maven.server.GenerateFeaturesMojo;

/**
 * liberty:generate-features goal tests when using an esa project
 */
public class GenerateFeaturesEsaSimpleTest extends BaseGenerateFeaturesTest {

    @Before
    public void setUp() throws Exception {
        setUpBeforeTest("../resources/esa-module");
    }

    @After
    public void cleanUp() throws Exception {
        cleanUpAfterTest();
    }

    @Test
    public void generateInEsaTest() throws Exception {
        runProcess("clean compile liberty:create liberty:generate-features");

        // verify that the target directory was created by compile goal
        assertTrue(formatOutput(processOutput)+"Target dir missing"+targetDir.getPath(), targetDir.exists());

        // verify that the generated features file was created
        assertTrue(formatOutput(processOutput)+"\nfeatureFile="+newFeatureFile, newFeatureFile.exists());

        // verify that the correct features are in the generated-features.xml
        Set<String> features = readFeatures(newFeatureFile);
        Set<String> expectedFeatures = new HashSet<String>(Arrays.asList("beanValidation-1.1", "jaxrs-2.0", "cdi-1.2", "mpHealth-1.0"));
        assertEquals("real features, expected features:"+features+expectedFeatures, expectedFeatures, features);
    }
}
