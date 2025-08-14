/*
 * Copyright (C) 2025 The Android Open Source Project.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.desktop.gpubenchmark;

import android.app.Instrumentation;
import android.device.collectors.util.SendToInstrumentation;
import android.os.Bundle;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import com.android.desktop.test.device.DeviceShell;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

@RunWith(AndroidJUnit4.class)
public class ClPeakTest {
    private UiDevice mDevice;
    private static final String LOG_TAG = "ClPeakTest";
    private static String sLaunchAppCmd;
    private static Instrumentation sInstrumentation;
    protected static DeviceShell sShell;
    private static final String CLPEAK_DEFAULT_PATH = "/data/local/tmp/clpeak";
    private static final String CLPEAK_MEM_ALLOC = "CLVK_MAX_MEM_ALLOC_SIZE_MB=1024";
    private static final String CLPEAK_SEARCH_PATH = "/data";
    private static final String CLPEAK_XML_OUTPUT_PATH = "/tmp/clpeak.xml";

    @Before
    public void setUp() throws Exception {
        Log.i(LOG_TAG, "Set Up");
        sInstrumentation = InstrumentationRegistry.getInstrumentation();
        mDevice = UiDevice.getInstance(sInstrumentation);
        sShell = new DeviceShell(sInstrumentation.getUiAutomation());

        String clpeakPath = null;

        String pathOut = sShell.execute("ls -R /data/local/tmp/");
        Log.i(LOG_TAG, "contents of default path = " + pathOut);
        // 1. Try the default path
        Log.i(LOG_TAG, "Checking default path: " + CLPEAK_DEFAULT_PATH);
        File clpeakFile = new File(CLPEAK_DEFAULT_PATH);
        if (clpeakFile.exists()) {
            clpeakPath = CLPEAK_DEFAULT_PATH;
            Log.i(LOG_TAG, "Clpeak found in default path: " + clpeakPath);
        } else {
            Log.i(LOG_TAG, "Clpeak not found or in default path: " + CLPEAK_DEFAULT_PATH);
            // 2. If not found in default path, use find command
            String findCommand =
                    String.format("find %s -type f -executable -name clpeak", CLPEAK_SEARCH_PATH);
            clpeakPath = sShell.execute(findCommand);
            if (clpeakPath == null || clpeakPath.trim().isEmpty()) {
                Log.e(
                        LOG_TAG,
                        "Clpeak binary not found in "
                                + CLPEAK_SEARCH_PATH
                                + ". Output of find command: "
                                + clpeakPath);
                throw new RuntimeException("Clpeak binary not found.");
            }
        }
        // Construct the command to be executed and manually set the env var for the memory
        // allocation and the file output.
        sLaunchAppCmd =
                String.format(
                        "env %s %s --xml-file %s",
                        CLPEAK_MEM_ALLOC, clpeakPath.trim(), CLPEAK_XML_OUTPUT_PATH);
        Log.i(LOG_TAG, "Launch command: " + sLaunchAppCmd);
    }

    @After
    public void tearDown() throws Exception {
        Log.i(LOG_TAG, "Tear Down");
        try {
            sShell.execute(String.format("rm %s", CLPEAK_XML_OUTPUT_PATH));
        } catch (Exception e) {
            Log.e(LOG_TAG, "Error removing file: " + e.getMessage());
        }
    }

    @Test
    public void executeClpeak() throws Exception {
        // Execute command and get output
        String commandOutput = null;
        try {
            commandOutput = sShell.execute(sLaunchAppCmd);
            Log.i(LOG_TAG, "Command output: " + commandOutput);
        } catch (Exception e) {
            Log.e(LOG_TAG, "Error executing command: " + e.getMessage());
            throw new RuntimeException("Error executing command", e);
        }
        try {
            String xmlContent = sShell.execute(String.format("cat %s", CLPEAK_XML_OUTPUT_PATH));
            if (xmlContent == null || xmlContent.isEmpty()) {
                Log.e(LOG_TAG, "XML output file is empty");
                throw new RuntimeException("XML output file is empty");
            }
            Map<String, Double> parsedData = parseXmlData(xmlContent);
            if (parsedData != null && !parsedData.isEmpty()) {
                printAllResultsToLog(parsedData);
                reportMetricsToInstrumentation(parsedData);
            } else {
                Log.e(LOG_TAG, "No metrics were parsed from XML output.");
                if (xmlContent != null && !xmlContent.isEmpty()) {
                    Log.e(LOG_TAG, "XML output was: " + xmlContent);
                }
                throw new RuntimeException("Failed to parse data from the XML output");
            }
        } catch (IOException | SAXException | ParserConfigurationException e) {
            Log.e(LOG_TAG, "Error parsing XML output: " + e.getMessage());
            throw new RuntimeException("Error parsing XML output", e);
        }

        Log.i(LOG_TAG, "Test run is finished");
    }

    private void printAllResultsToLog(Map<String, Double> metrics) {
        Log.i(LOG_TAG, "ClPeak Results:");
        for (Map.Entry<String, Double> entry : metrics.entrySet()) {
            Log.i(LOG_TAG, entry.getKey() + ": " + entry.getValue());
        }
    }

    private void reportMetricsToInstrumentation(Map<String, Double> metrics) {
        Bundle bundle = new Bundle();
        for (Map.Entry<String, Double> entry : metrics.entrySet()) {
            bundle.putDouble(entry.getKey(), entry.getValue());
        }
        SendToInstrumentation.sendBundle(sInstrumentation, bundle);
        Log.i(LOG_TAG, "Metrics reported to instrumentation: " + metrics);
    }
    // Helper function to extract values
    public static Map<String, Double> parseXmlData(String xmlData)
            throws ParserConfigurationException, IOException, SAXException {
        Map<String, Double> results = new HashMap<>();
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        DocumentBuilder builder = factory.newDocumentBuilder();
        InputStream inputStream = new ByteArrayInputStream(xmlData.getBytes());
        Document doc = builder.parse(inputStream);
        doc.getDocumentElement().normalize();

        NodeList deviceNodes = doc.getElementsByTagName("device");
        if (deviceNodes.getLength() == 0) {
            Log.e(LOG_TAG, "No device nodes found in XML");
            return results;
        }
        Element deviceElement = (Element) deviceNodes.item(0);

        extractValues(results, deviceElement, "global_memory_bandwidth", "gbps");
        extractValues(results, deviceElement, "single_precision_compute", "gflops");
        extractValues(results, deviceElement, "half_precision_compute", "gflops");
        extractValues(results, deviceElement, "integer_compute", "giops");
        extractValues(results, deviceElement, "integer_compute_fast", "giops");
        extractValues(results, deviceElement, "integer_compute_char", "giops");
        extractValues(results, deviceElement, "integer_compute_short", "giops");
        extractValues(results, deviceElement, "transfer_bandwidth", "gbps");
        extractSingleValue(results, deviceElement, "kernel_launch_latency", "us");

        return results;
    }

    private static void extractValues(
            Map<String, Double> results, Element deviceElement, String tag, String unit) {
        NodeList nodes = deviceElement.getElementsByTagName(tag);
        if (nodes.getLength() > 0) {
            Element bandwidthElement = (Element) nodes.item(0);
            NodeList childNodes = bandwidthElement.getElementsByTagName("*");
            for (int i = 0; i < childNodes.getLength(); i++) {
                Node node = childNodes.item(i);
                if (node.getNodeType() == Node.ELEMENT_NODE) {
                    Element element = (Element) node;
                    String key = tag + "_" + element.getTagName() + "_" + unit;
                    double value = Double.parseDouble(element.getTextContent());
                    results.put(key, value);
                }
            }
        }
    }

    private static void extractSingleValue(
            Map<String, Double> results, Element deviceElement, String tag, String unit) {
        NodeList nodes = deviceElement.getElementsByTagName(tag);
        if (nodes.getLength() > 0) {
            Element element = (Element) nodes.item(0);
            double value = Double.parseDouble(element.getTextContent());
            String key = tag + "_" + unit;
            results.put(key, value);
        }
    }
}
