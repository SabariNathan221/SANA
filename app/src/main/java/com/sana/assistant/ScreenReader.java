
package com.sana.assistant;

import android.graphics.Rect;
import android.os.SystemClock;

import java.util.UUID;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

public class ScreenReader {

    private static final String TAG = "SANA_SCREEN";

    private static final int MAX_NODES = 800;

    private static final int MAX_DEPTH = 50;

    private static final int MAX_TEXT_LENGTH = 200;

    private static final long SNAPSHOT_MAX_AGE_MS = 30000;

    private static JSONObject latestSnapshot;

    private static final int MAX_PRIVACY_NODES = 1000;

    private static final int MAX_PRIVACY_DEPTH = 50;

    private static final java.util.regex.Pattern
            PRIVATE_SCREEN_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?iu)\\b(?:"
                    + "enter\\s+(?:your\\s+)?"
                    + "(?:password|pin|otp|passcode|cvv|cvc"
                    + "|verification\\s+code"
                    + "|security\\s+code)"
                    + "|upi\\s*pin"
                    + "|confirm\\s+(?:your\\s+)?password"
                    + "|confirm\\s+payment"
                    + "|authorize\\s+payment"
                    + "|payment\\s+authorization"
                    + "|verify\\s+your\\s+identity"
                    + "|biometric\\s+authentication"
                    + ")\\b"
            );

    private static boolean containsPrivateLabel(
            CharSequence value
    ) {

        return value != null
                && PRIVATE_SCREEN_PATTERN
                .matcher(value)
                .find();
    }

    private static boolean isSensitiveInput(
            AccessibilityNodeInfo node
    ) {

        if (node.isPassword()) {
            return true;
        }

        int inputType = node.getInputType();

        int inputClass = inputType
                & android.text.InputType.TYPE_MASK_CLASS;

        int variation = inputType
                & android.text.InputType.TYPE_MASK_VARIATION;

        if (inputClass
                == android.text.InputType.TYPE_CLASS_TEXT) {

            return variation
                    == android.text.InputType
                    .TYPE_TEXT_VARIATION_PASSWORD

                    || variation
                    == android.text.InputType
                    .TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

                    || variation
                    == android.text.InputType
                    .TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }

        return inputClass
                == android.text.InputType.TYPE_CLASS_NUMBER

                && variation
                == android.text.InputType
                .TYPE_NUMBER_VARIATION_PASSWORD;
    }

    private static boolean isProtectedTree(
            AccessibilityNodeInfo node,
            int depth,
            int[] visited
    ) {

        if (node == null
                || depth > MAX_PRIVACY_DEPTH
                || visited[0] >= MAX_PRIVACY_NODES) {

            return true;
        }

        visited[0]++;

        if (node.isVisibleToUser()) {

            if (isSensitiveInput(node)) {
                return true;
            }

            if (containsPrivateLabel(
                    node.getContentDescription())) {

                return true;
            }

            if (containsPrivateLabel(node.getHintText())) {

                return true;
            }

            if (!node.isEditable()
                    && containsPrivateLabel(node.getText())) {

                return true;
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {

            AccessibilityNodeInfo child =
                    node.getChild(i);

            if (child == null) {

                return true;
            }

            try {

                if (isProtectedTree(
                        child,
                        depth + 1,
                        visited)) {

                    return true;
                }

            } finally {

                child.recycle();
            }
        }

        return false;
    }

    private static boolean isProtectedScreen(
            AccessibilityNodeInfo root
    ) {

        try {

            return isProtectedTree(
                    root,
                    0,
                    new int[]{0}
            );

        } catch (Exception e) {

            return true;
        }
    }

    public static JSONObject validateCurrentScreenPrivacy() {

        AccessibilityNodeInfo root = null;

        try {

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Accessibility Service unavailable"
                );
            }

            android.app.KeyguardManager keyguard =
                    (android.app.KeyguardManager)
                            service.getSystemService(
                                    android.content.Context
                                            .KEYGUARD_SERVICE
                            );

            android.os.PowerManager powerManager =
                    (android.os.PowerManager)
                            service.getSystemService(
                                    android.content.Context
                                            .POWER_SERVICE
                            );

            if (keyguard == null
                    || keyguard.isKeyguardLocked()
                    || powerManager == null
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Screen is locked or inactive"
                );
            }

            root = service.getRootInActiveWindow();

            if (isProtectedScreen(root)) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Protected or unavailable screen"
                );
            }

            if (keyguard.isKeyguardLocked()
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Screen became unavailable"
                );
            }

            return validationResult(
                    true,
                    "Screen privacy validation passed"
            );

        } catch (Exception e) {

            invalidateSnapshot();

            return validationResult(
                    false,
                    "Screen privacy validation failed"
            );

        } finally {

            if (root != null) {
                root.recycle();
            }
        }
    }

    private static synchronized void storeSnapshot(
            JSONObject snapshot
    ) throws Exception {

        latestSnapshot =
                new JSONObject(snapshot.toString());
    }

    public static synchronized void invalidateSnapshot() {

        latestSnapshot = null;
    }

    public static synchronized JSONObject getSnapshot(
            String snapshotId
    ) {

        if (latestSnapshot == null
                || snapshotId == null
                || !snapshotId.equals(
                        latestSnapshot.optString("snapshot_id")
                )) {

            return null;
        }

        long capturedAt = latestSnapshot.optLong(
                "captured_at_ms", -1
        );

        long age =
                SystemClock.elapsedRealtime() - capturedAt;

        if (capturedAt < 0
                || age < 0
                || age > SNAPSHOT_MAX_AGE_MS) {

            latestSnapshot = null;

            return null;
        }

        try {

            return new JSONObject(
                    latestSnapshot.toString()
            );

        } catch (Exception e) {

            return null;
        }
    }


    // ==========================================
    // READ CURRENT SCREEN
    // ==========================================

    public static JSONObject validateSnapshot(
            String snapshotId
    ) {

        AccessibilityNodeInfo root = null;

        try {

            JSONObject snapshot = getSnapshot(snapshotId);

            if (snapshot == null) {
                return validationResult(
                        false,
                        "Snapshot invalid or expired"
                );
            }

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {
                invalidateSnapshot();

                return validationResult(
                        false,
                        "Accessibility Service unavailable"
                );
            }

            android.app.KeyguardManager keyguard =
                    (android.app.KeyguardManager)
                            service.getSystemService(
                                    android.content.Context.KEYGUARD_SERVICE
                            );

            if (keyguard == null || keyguard.isKeyguardLocked()) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Screen actions require an unlocked device"
                );
            }

            root = service.getRootInActiveWindow();

            if (root == null) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Current screen unavailable"
                );
            }

            if (!validateCurrentScreenPrivacy()
                    .optBoolean("success")) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Protected or unavailable screen"
                );
            }

            CharSequence packageValue =
                    root.getPackageName();

            String currentPackage =
                    packageValue == null
                            ? ""
                            : packageValue.toString();

            String capturedPackage =
                    snapshot.optString("package_name");

            if (currentPackage.isEmpty()
                    || !currentPackage.equals(capturedPackage)) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Active application changed"
                );
            }

            int capturedWindow =
                    snapshot.optInt("window_id", -1);

            if (capturedWindow < 0
                    || root.getWindowId() != capturedWindow) {

                invalidateSnapshot();

                return validationResult(
                        false,
                        "Active window changed"
                );
            }

            if (getSnapshot(snapshotId) == null) {

                return validationResult(
                        false,
                        "Snapshot expired or replaced"
                );
            }

            return validationResult(
                    true,
                    "Snapshot window validated"
            );

        } catch (Exception e) {

            invalidateSnapshot();

            Log.e(TAG, "Snapshot validation failed", e);

            return validationResult(
                    false,
                    "Unable to validate snapshot"
            );

        } finally {

            if (root != null) {
                root.recycle();
            }
        }
    }


    private static JSONObject validationResult(
            boolean success,
            String message
    ) {

        JSONObject response = new JSONObject();

        try {

            response.put("success", success);
            response.put("message", message);

        } catch (Exception e) {

            Log.e(TAG, "Validation response failed", e);
        }

        return response;
    }


    public AccessibilityNodeInfo resolveElement(
            String snapshotId,
            int elementId
    ) {

        AccessibilityNodeInfo current = null;

        try {

            if (elementId < 0) {
                return null;
            }

            JSONObject validation =
                    validateSnapshot(snapshotId);

            if (!validation.optBoolean("success")) {
                return null;
            }

            JSONObject snapshot =
                    getSnapshot(snapshotId);

            if (snapshot == null) {
                return null;
            }

            JSONArray elements =
                    snapshot.optJSONArray("elements");

            if (elements == null
                    || elementId >= elements.length()) {

                return null;
            }

            JSONObject expected =
                    elements.optJSONObject(elementId);

            if (expected == null
                    || expected.optInt("element_id", -1)
                    != elementId) {

                return null;
            }

            JSONArray path =
                    expected.optJSONArray("node_path");

            if (path == null
                    || path.length() > MAX_DEPTH) {

                return null;
            }

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {
                return null;
            }

            current = service.getRootInActiveWindow();

            if (current == null) {
                return null;
            }

            if (current.getWindowId()
                    != snapshot.optInt("window_id", -1)
                    || !safeText(current.getPackageName())
                    .equals(snapshot.optString("package_name"))) {

                return null;
            }

            // Traverse the captured accessibility path.

            for (int i = 0; i < path.length(); i++) {

                if (current.isPassword()) {
                    return null;
                }

                int childIndex = path.optInt(i, -1);

                if (childIndex < 0
                        || childIndex >= current.getChildCount()) {

                    return null;
                }

                AccessibilityNodeInfo child =
                        current.getChild(childIndex);

                if (child == null) {
                    return null;
                }

                current.recycle();

                current = child;
            }

            if (!current.refresh()
                    || !matchesCapturedElement(current, expected)) {

                Log.d(TAG, "Element validation rejected");

                return null;
            }

            if (!validateSnapshot(snapshotId)
                    .optBoolean("success")) {

                return null;
            }

            if (!current.refresh()
                    || !matchesCapturedElement(current, expected)) {

                return null;
            }

            AccessibilityNodeInfo resolved = current;

            current = null;

            Log.d(TAG, "Element validation passed");

            // Caller must recycle the returned node.

            return resolved;

        } catch (Exception e) {

            Log.e(TAG, "Element resolution failed", e);

            return null;

        } finally {

            if (current != null) {
                current.recycle();
            }
        }
    }


    private boolean matchesCapturedElement(
            AccessibilityNodeInfo node,
            JSONObject expected
    ) {

        if (node == null
                || node.isPassword()
                || !node.isVisibleToUser()
                || !node.isEnabled()) {

            return false;
        }

        if (!safeText(node.getClassName())
                .equals(expected.optString("class_name"))) {

            return false;
        }

        if (!safeText(node.getViewIdResourceName())
                .equals(expected.optString("view_id"))) {

            return false;
        }

        if (node.isEditable()
                != expected.optBoolean("editable")) {

            return false;
        }

        String currentText = node.isEditable()
                ? ""
                : safeText(node.getText());

        if (!currentText.equals(
                expected.optString("text"))) {

            return false;
        }

        if (!safeText(node.getContentDescription())
                .equals(expected.optString("description"))) {

            return false;
        }

        if (node.isClickable()
                != expected.optBoolean("clickable")
                || node.isScrollable()
                != expected.optBoolean("scrollable")
                || node.isSelected()
                != expected.optBoolean("selected")
                || node.isChecked()
                != expected.optBoolean("checked")) {

            return false;
        }

        JSONObject position =
                expected.optJSONObject("bounds");

        if (position == null) {
            return false;
        }

        Rect bounds = new Rect();

        node.getBoundsInScreen(bounds);

        return bounds.left == position.optInt("left")
                && bounds.top == position.optInt("top")
                && bounds.right == position.optInt("right")
                && bounds.bottom == position.optInt("bottom");
    }


    public synchronized JSONObject readCurrentScreen() {

        invalidateSnapshot();

        AccessibilityNodeInfo root = null;

        try {

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {

                return error(
                        "Accessibility Service is not connected"
                );
            }

            android.app.KeyguardManager keyguard =
                    (android.app.KeyguardManager)
                            service.getSystemService(
                                    android.content.Context.KEYGUARD_SERVICE
                            );

            if (keyguard == null
                    || keyguard.isKeyguardLocked()) {

                invalidateSnapshot();

                return error(
                        "Screen reading requires an unlocked device"
                );
            }

            android.os.PowerManager powerManager =
                    (android.os.PowerManager)
                            service.getSystemService(
                                    android.content.Context.POWER_SERVICE
                            );

            if (powerManager == null
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return error(
                        "Screen reading requires an active display"
                );
            }

            root = service.getRootInActiveWindow();

            if (root == null) {

                return error(
                        "Current screen is unavailable"
                );
            }

            if (isProtectedScreen(root)) {

                invalidateSnapshot();

                return error(
                        "Protected or unavailable screen"
                );
            }

            JSONArray elements = new JSONArray();

            int[] visited = {0};

            collectNodes(
                    root,
                    elements,
                    0,
                    visited,
                    new JSONArray()
            );

            JSONObject response = new JSONObject();

            response.put("success", true);

            response.put(
                    "snapshot_id",
                    UUID.randomUUID().toString()
            );

            response.put(
                    "captured_at_ms",
                    SystemClock.elapsedRealtime()
            );

            response.put(
                    "window_id",
                    root.getWindowId()
            );

            response.put(
                    "package_name",
                    safeText(root.getPackageName())
            );

            response.put(
                    "element_count",
                    elements.length()
            );

            response.put(
                    "possibly_truncated",
                    visited[0] >= MAX_NODES
            );

            response.put("elements", elements);

            if (keyguard.isKeyguardLocked()
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return error(
                        "Screen became unavailable during capture"
                );
            }

            if (isProtectedScreen(root)
                    || !validateCurrentScreenPrivacy()
                    .optBoolean("success")) {

                invalidateSnapshot();

                return error(
                        "Screen privacy validation rejected capture"
                );
            }

            storeSnapshot(response);

            Log.d(
                    TAG,
                    "Screen inspected. Elements: "
                            + elements.length()
            );

            return response;

        } catch (Exception e) {

            Log.e(TAG, "Screen reading failed", e);

            return error("Unable to read current screen");

        } finally {

            if (root != null) {

                root.recycle();
            }
        }
    }


    // ==========================================
    // COLLECT ACCESSIBILITY NODES
    // ==========================================

    private void collectNodes(
            AccessibilityNodeInfo node,
            JSONArray elements,
            int depth,
            int[] visited,
            JSONArray nodePath
    ) throws Exception {

        if (node == null ||
                depth > MAX_DEPTH ||
                visited[0] >= MAX_NODES) {

            return;
        }

        visited[0]++;

        // Never collect password field content

        if (node.isPassword()) {

            return;
        }

        if (node.isVisibleToUser()) {

            String text = node.isEditable()
                    ? ""
                    : safeText(node.getText());

            String description =
                    safeText(node.getContentDescription());

            boolean useful =
                    !text.isEmpty() ||
                            !description.isEmpty() ||
                            node.isClickable() ||
                            node.isEditable() ||
                            node.isScrollable();

            if (useful) {

                JSONObject element = new JSONObject();

                element.put(
                        "element_id",
                        elements.length()
                );

                element.put(
                        "node_path",
                        new JSONArray(nodePath.toString())
                );

                element.put("text", text);

                element.put(
                        "description",
                        description
                );

                element.put(
                        "class_name",
                        safeText(node.getClassName())
                );

                element.put(
                        "view_id",
                        safeText(
                                node.getViewIdResourceName()
                        )
                );

                element.put(
                        "clickable",
                        node.isClickable()
                );

                element.put(
                        "editable",
                        node.isEditable()
                );

                element.put(
                        "scrollable",
                        node.isScrollable()
                );

                element.put(
                        "enabled",
                        node.isEnabled()
                );

                element.put(
                        "selected",
                        node.isSelected()
                );

                element.put(
                        "checked",
                        node.isChecked()
                );


                // SCREEN POSITION

                Rect bounds = new Rect();

                node.getBoundsInScreen(bounds);

                JSONObject position = new JSONObject();

                position.put("left", bounds.left);

                position.put("top", bounds.top);

                position.put("right", bounds.right);

                position.put("bottom", bounds.bottom);

                position.put(
                        "center_x",
                        bounds.centerX()
                );

                position.put(
                        "center_y",
                        bounds.centerY()
                );

                element.put("bounds", position);

                elements.put(element);
            }
        }


        // READ CHILD ELEMENTS

        for (int i = 0; i < node.getChildCount(); i++) {

            if (visited[0] >= MAX_NODES) {

                break;
            }

            AccessibilityNodeInfo child =
                    node.getChild(i);

            if (child != null) {

                try {

                    JSONArray childPath =
                            new JSONArray(nodePath.toString());

                    childPath.put(i);

                    collectNodes(
                            child,
                            elements,
                            depth + 1,
                            visited,
                            childPath
                    );

                } finally {

                    child.recycle();
                }
            }
        }
    }


    // ==========================================
    // SAFE TEXT CONVERSION
    // ==========================================

    // ==========================================
    // SENSITIVE INFORMATION FILTERING
    // ==========================================

    private static final java.util.regex.Pattern SECRET_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?iu)(\\b(?:otp|one[- ]time password"
                    + "|verification code|security code"
                    + "|passcode|password|upi\\s*pin|pin"
                    + "|cvv|cvc|api[_ -]?key"
                    + "|access[_ -]?token|refresh[_ -]?token"
                    + "|secret[_ -]?key)"
                    + "\\b\\s*(?:(?:is|equals)\\s+|[:=]\\s*)?)"
                    + "([\\p{L}\\p{N}_./+@#$%!?=-]+)"
            );

    private static final java.util.regex.Pattern CARD_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)"
            );

    private static final java.util.regex.Pattern TOKEN_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?i)\\b(?:"
                    + "AIza[0-9A-Za-z_-]{20,}"
                    + "|sk-[0-9A-Za-z_-]{16,}"
                    + "|ghp_[0-9A-Za-z]{20,}"
                    + "|github_pat_[0-9A-Za-z_]{20,}"
                    + "|eyJ[0-9A-Za-z_-]+"
                    + "\\.[0-9A-Za-z_-]+"
                    + "\\.[0-9A-Za-z_-]+"
                    + ")\\b"
            );

    private static final java.util.regex.Pattern BEARER_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?i)(\\bBearer\\s+)"
                    + "[0-9A-Za-z._~+/=-]+"
            );

    public static String filterSensitiveText(String value) {

        if (value == null || value.isEmpty()) {

            return "";
        }

        String filtered = value;

        filtered = TOKEN_PATTERN.matcher(filtered)
                .replaceAll("[REDACTED]");

        filtered = BEARER_PATTERN.matcher(filtered)
                .replaceAll("$1[REDACTED]");

        filtered = SECRET_PATTERN.matcher(filtered)
                .replaceAll("$1[REDACTED]");

        filtered = CARD_PATTERN.matcher(filtered)
                .replaceAll("[REDACTED]");

        return filtered;
    }

    // SANA_EDITABLE_OBSERVATION_V2
    public String readTaskEditableValue(
            String snapshotId, int elementId) {

        AccessibilityNodeInfo node = null;

        try {
            if (!validateSnapshot(snapshotId)
                    .optBoolean("success")) {
                return "";
            }

            node = resolveElement(snapshotId, elementId);

            if (node == null
                    || node.isPassword()
                    || !node.isEditable()
                    || !node.isVisibleToUser()
                    || !node.isEnabled()) {
                return "";
            }

            int inputType = node.getInputType();

            int inputClass = inputType & 15;
            int variation = inputType & 4080;

            if ((inputClass == 1 &&
                    (variation == 128
                    || variation == 144
                    || variation == 224))
                    || (inputClass == 2
                    && variation == 16)) {
                return "";
            }

            String value = safeText(node.getText());
            String filtered = filterSensitiveText(value);

            if (!value.equals(filtered)) {
                return "";
            }

            if (!validateSnapshot(snapshotId)
                    .optBoolean("success")) {
                return "";
            }

            return filtered;

        } catch (Exception error) {
            return "";

        } finally {
            if (node != null) {
                node.recycle();
            }
        }
    }

    public JSONObject createPrivacyFilteredSnapshot(
            String snapshotId
    ) {

        try {

            JSONObject validation =
                    validateSnapshot(snapshotId);

            if (!validation.optBoolean("success")) {

                return error("Snapshot unavailable");
            }

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {

                return error("Accessibility unavailable");
            }

            android.os.PowerManager powerManager =
                    (android.os.PowerManager)
                            service.getSystemService(
                                    android.content.Context.POWER_SERVICE
                            );

            if (powerManager == null
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return error("Display is not active");
            }

            JSONObject original = getSnapshot(snapshotId);

            if (original == null) {

                return error("Snapshot invalid or expired");
            }

            JSONArray originalElements =
                    original.getJSONArray("elements");

            JSONArray filteredElements = new JSONArray();

            int filteredCount = 0;

            for (int i = 0;
                    i < originalElements.length();
                    i++) {

                JSONObject source =
                        originalElements.getJSONObject(i);

                JSONObject element = new JSONObject();

                boolean editable =
                        source.optBoolean("editable");

                String originalText =
                        source.optString("text");

                String originalDescription =
                        source.optString("description");

                String text = editable
                        ? ""
                        : filterSensitiveText(originalText);

                String description = editable
                        ? ""
                        : filterSensitiveText(
                                originalDescription
                        );

                boolean redacted =
                        !text.equals(originalText)
                        || !description.equals(
                                originalDescription
                        );

                if (redacted) {

                    filteredCount++;
                }

                element.put(
                        "element_id",
                        source.getInt("element_id")
                );

                element.put("text", text);

                element.put("description", description);

                element.put(
                        "class_name",
                        filterSensitiveText(
                                source.optString("class_name")
                        )
                );

                element.put(
                        "clickable",
                        source.optBoolean("clickable")
                );

                element.put("editable", editable);

                element.put(
                        "scrollable",
                        source.optBoolean("scrollable")
                );

                element.put(
                        "enabled",
                        source.optBoolean("enabled")
                );

                element.put(
                        "selected",
                        source.optBoolean("selected")
                );

                element.put(
                        "checked",
                        source.optBoolean("checked")
                );

                element.put("redacted", redacted);

                filteredElements.put(element);
            }

            JSONObject response = new JSONObject();

            response.put("success", true);

            response.put("snapshot_id", snapshotId);

            response.put(
                    "package_name",
                    original.getString("package_name")
            );

            response.put(
                    "element_count",
                    filteredElements.length()
            );

            response.put(
                    "possibly_truncated",
                    original.optBoolean("possibly_truncated")
            );

            response.put("privacy_filtered", true);

            response.put("redacted_count", filteredCount);

            // Pattern filtering alone is not sufficient
            // to authorize external transmission.

            response.put("external_sharing_allowed", false);

            response.put("elements", filteredElements);

            if (!validateSnapshot(snapshotId)
                    .optBoolean("success")
                    || !powerManager.isInteractive()) {

                invalidateSnapshot();

                return error(
                        "Screen changed during privacy filtering"
                );
            }

            Log.d(
                    TAG,
                    "Privacy filtering completed. Redacted elements: "
                            + filteredCount
            );

            return response;

        } catch (Exception e) {

            return error("Privacy filtering failed");
        }
    }

    private String safeText(CharSequence value) {

        if (value == null) {

            return "";
        }

        String text = value.toString().trim();

        if (text.length() > MAX_TEXT_LENGTH) {

            return text.substring(
                    0,
                    MAX_TEXT_LENGTH
            );
        }

        return text;
    }


    // ==========================================
    // ERROR RESPONSE
    // ==========================================

    private JSONObject error(String message) {

        JSONObject response = new JSONObject();

        try {

            response.put("success", false);

            response.put("message", message);

        } catch (Exception e) {

            Log.e(TAG, "JSON error", e);
        }

        return response;
    }
}
