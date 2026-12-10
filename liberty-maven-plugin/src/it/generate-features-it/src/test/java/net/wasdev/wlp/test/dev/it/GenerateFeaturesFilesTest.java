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

/**
 * liberty:generate-features goal tests when using all supported file types
 */
public class GenerateFeaturesFilesTest extends BaseGenerateFeaturesTest {

    public static final String APP_DROPINS_DIR = "target/liberty/wlp/usr/servers/defaultServer/dropins";
    public static final String APP_SHORT_NAME = "dev-sample-proj-1.0-SNAPSHOT";
    public static final String APP_NAME_XML = APP_SHORT_NAME + ".war.xml";
    public static final String APP_NAME_WAR = APP_SHORT_NAME + ".war";
    public static final String APP_NAME_ENDING_EAR_XML = ".ear.xml";
    public static final String APP_NAME_ENDING_WAR = ".war";
    public static final String APP_NAME_ENDING_EAR = ".ear";
    public static final String APP_NAME_ENDING_JAR = ".jar";
    public static final String APP_NAME_ENDING_RAR = ".rar";
    public static final String APP_NAME_ENDING_ZIP = ".zip";
    public static final String APP_NAME_ENDING_CBA = ".cba";
    public static final String APP_NAME_ENDING_EBA = ".eba";
    public static final String APP_NAME_ENDING_ERR = ".nfg";
    public static final String ERR_MSG = "This file(s) cannot be analyzed for Liberty features because the file extension is not supported:";

    @Before
    public void setUp() throws Exception {
        setUpBeforeTest("../resources/basic-dev-project");
    }

    @After
    public void cleanUp() throws Exception {
        cleanUpAfterTest();
    }

    @Test
    public void generateWarXmlTest() throws Exception {
        // Generate a .war.xml file in the dropins directory
        runProcess("clean compile liberty:create liberty:deploy");
        runProcess("liberty:generate-features");

        // verify that the target directory was created by compile goal
        assertTrue(formatOutput(processOutput)+"\nTarget dir missing"+targetDir.getPath(), targetDir.exists());

        // verify that the app file was created by deploy goal
        File appDir = new File(tempProj, APP_DROPINS_DIR);
        File appFile = new File(appDir, APP_NAME_XML);
        assertTrue(formatOutput(processOutput)+"\nApp file missing"+appFile.getPath(), appFile.exists());

        // verify that the generated features file was created
        assertTrue(formatOutput(processOutput)+"\nfeatureFile="+newFeatureFile, newFeatureFile.exists());

        // verify that the correct features are in the generated-features.xml
        Set<String> features = readFeatures(newFeatureFile);
        Set<String> expectedFeatures = getExpectedGeneratedFeaturesSet();
        assertEquals("real features, expected features:"+features+expectedFeatures, expectedFeatures, features);
    }

    @Test
    public void generateEarXmlTest() throws Exception {
        // Generate a .war.xml file in the dropins directory
        runProcess("clean compile liberty:create liberty:deploy");

        // verify that the target directory was created by compile goal
        assertTrue(formatOutput(processOutput)+"\nTarget dir missing"+targetDir.getPath(), targetDir.exists());

        // verify that the app file was created by deploy goal
        File appDir = new File(tempProj, APP_DROPINS_DIR);
        File appFile = new File(appDir, APP_NAME_XML);
        assertTrue(formatOutput(processOutput)+"\nApp file missing"+appFile.getPath(), appFile.exists());

        // Rename the deploy file to the file to test: .ear.xml
        File appFileNew = new File(appDir, APP_SHORT_NAME + APP_NAME_ENDING_EAR_XML);
        appFile.renameTo(appFileNew);
        runProcess("liberty:generate-features");

        // verify that the generated features file was created
        assertTrue(formatOutput(processOutput)+"\nfeatureFile="+newFeatureFile, newFeatureFile.exists());

        // verify that the correct features are in the generated-features.xml
        Set<String> features = readFeatures(newFeatureFile);
        Set<String> expectedFeatures = getExpectedGeneratedFeaturesSet();
        assertEquals("real features, expected features:"+features+expectedFeatures, expectedFeatures, features);
    }

    @Test
    public void generateWarTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_WAR);
    }

    @Test
    public void generateEarTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_EAR);
    }

    @Test
    public void generateJarTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_JAR);
    }

    @Test
    public void generateRarTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_RAR);
    }

    @Test
    public void generateZipTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_ZIP);
    }

    @Test
    public void generateCbaTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_CBA);
    }

    @Test
    public void generateEbaTest() throws Exception {
        generateForFileType(APP_NAME_ENDING_EBA);
    }

    @Test
    public void generateErrTest() throws Exception {
        prepareFiles(APP_NAME_ENDING_ERR);
        runProcess("liberty:generate-features");
        assertTrue("Could not find the file extension support message in the process output.\nExpected: " +
                ERR_MSG + "\n" + formatOutput(processOutput),
                processOutput.contains(ERR_MSG));
    }

    public void generateForFileType(String file_type) throws Exception {
        prepareFiles(file_type);
        runProcess("liberty:generate-features");

        // verify that the generated features file was created
        assertTrue(formatOutput(processOutput)+"\nfeatureFile="+newFeatureFile, newFeatureFile.exists());

        // verify that the correct features are in the generated-features.xml
        Set<String> features = readFeatures(newFeatureFile);
        Set<String> expectedFeatures = getExpectedGeneratedFeaturesSet();
        assertEquals("real features, expected features:"+features+expectedFeatures, expectedFeatures, features);
    }

    public void prepareFiles(String file_type) throws Exception {
        // Generate a .war file in the target directory and create server
        runProcess("clean package liberty:create");

        // verify that the target directory was created by package goal
        assertTrue(formatOutput(processOutput)+"\nTarget dir missing"+targetDir.getPath(), targetDir.exists());

        // verify that the app .war file was created by package goal
        File appFile = new File(targetDir, APP_NAME_WAR);
        assertTrue(formatOutput(processOutput)+"\nApp file missing"+appFile.getPath(), appFile.exists());

        // Copy the packaged file to the dropins dir with name and file type for testing
        Files.copy(appFile.toPath(), tempProj.toPath().resolve(APP_DROPINS_DIR).resolve(APP_SHORT_NAME + file_type));
    }

    protected Set<String> getExpectedGeneratedFeaturesSet() {
        return new HashSet<String>(Arrays.asList("servlet-4.0", "jaxrs-2.1"));
    }
}
