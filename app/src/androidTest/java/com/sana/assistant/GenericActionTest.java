package com.sana.assistant;

import android.content.Context;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GenericActionTest {

    private static final String TAG = "SANA_GENERIC_TEST";

    @Test
    public void testSnapshotGeneration() throws Exception {

        assertNotNull(
                "Accessibility Service is not connected",
                SanaAccessibilityService.getInstance()
        );

        ScreenReader reader = new ScreenReader();

        JSONObject snapshot = reader.readCurrentScreen();

        assertTrue(
                "Screen reading failed",
                snapshot.optBoolean("success")
        );

        String snapshotId =
                snapshot.optString("snapshot_id");

        assertFalse(
                "Snapshot ID missing",
                snapshotId.isEmpty()
        );

        assertFalse(
                "Package name missing",
                snapshot.optString("package_name").isEmpty()
        );

        JSONArray elements =
                snapshot.optJSONArray("elements");

        assertNotNull(
                "Screen elements missing",
                elements
        );

        assertNotNull(
                "Stored snapshot unavailable",
                ScreenReader.getSnapshot(snapshotId)
        );

        for (int i = 0; i < elements.length(); i++) {

            JSONObject element =
                    elements.getJSONObject(i);

            assertEquals(
                    i,
                    element.getInt("element_id")
            );

            assertNotNull(
                    "Node path missing",
                    element.optJSONArray("node_path")
            );
        }

        Log.i(
                TAG,
                "PASS: Snapshot generation. Element count: "
                        + elements.length()
        );
    }


    @Test
    public void testInvalidSnapshotRejection()
            throws Exception {

        Context context =
                InstrumentationRegistry
                        .getInstrumentation()
                        .getTargetContext();

        DeviceController controller =
                new DeviceController(context);

        JSONObject arguments = new JSONObject();

        arguments.put(
                "snapshot_id",
                java.util.UUID.randomUUID().toString()
        );

        arguments.put("element_id", 0);

        JSONObject result = controller.execute(
                "click_element",
                arguments
        );

        assertFalse(
                "Invalid snapshot must be rejected",
                result.optBoolean("success")
        );

        Log.i(
                TAG,
                "PASS: Invalid snapshot rejected"
        );
    }


    @Test
    public void testInvalidArguments()
            throws Exception {

        Context context =
                InstrumentationRegistry
                        .getInstrumentation()
                        .getTargetContext();

        DeviceController controller =
                new DeviceController(context);

        JSONObject arguments = new JSONObject();

        arguments.put(
                "snapshot_id",
                java.util.UUID.randomUUID().toString()
        );

        arguments.put("element_id", -1);

        JSONObject result = controller.execute(
                "click_element",
                arguments
        );

        assertFalse(
                "Negative element ID must be rejected",
                result.optBoolean("success")
        );

        Log.i(
                TAG,
                "PASS: Invalid arguments rejected"
        );
    }
}