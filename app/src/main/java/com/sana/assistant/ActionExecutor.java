
package com.sana.assistant;

import android.content.Context;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.util.Locale;

public class ActionExecutor {

    private static final String TAG = "SANA_ACTION";

    private static final int MAX_NODES = 300;
    private static final int MAX_DEPTH = 30;

    private final Handler handler =
            new Handler(Looper.getMainLooper());


    // ==========================================
    // ACCESSIBILITY SERVICE
    // ==========================================

    private boolean isScreenActionAllowed() {

        JSONObject validation =
                ScreenReader.validateCurrentScreenPrivacy();

        boolean allowed =
                validation.optBoolean("success", false);

        if (!allowed) {

            ScreenReader.invalidateSnapshot();

            Log.w(
                    TAG,
                    "Action rejected by screen privacy protection"
            );
        }

        return allowed;
    }

    private SanaAccessibilityService getService() {

        return SanaAccessibilityService.getInstance();
    }


    // ==========================================
    // FIND ELEMENT BY TEXT
    // ==========================================

    private AccessibilityNodeInfo findElement(
            AccessibilityNodeInfo node,
            String target,
            int depth,
            int[] visited
    ) {

        if (node == null ||
                depth > MAX_DEPTH ||
                visited[0] >= MAX_NODES) {

            return null;
        }

        visited[0]++;

        if (node.isPassword()) {

            return null;
        }

        String text = node.getText() == null
                ? ""
                : node.getText().toString();

        String description =
                node.getContentDescription() == null
                        ? ""
                        : node.getContentDescription().toString();

        if (node.isVisibleToUser()
                && node.isEnabled()
                && !node.isEditable()
                && (text.equalsIgnoreCase(target)
                || description.equalsIgnoreCase(target))) {

            return AccessibilityNodeInfo.obtain(node);
        }

        for (int i = 0; i < node.getChildCount(); i++) {

            if (visited[0] >= MAX_NODES) {
                break;
            }

            AccessibilityNodeInfo child = node.getChild(i);

            if (child == null) {
                continue;
            }

            try {

                AccessibilityNodeInfo found =
                        findElement(
                                child,
                                target,
                                depth + 1,
                                visited
                        );

                if (found != null) {
                    return found;
                }

            } finally {

                child.recycle();
            }
        }

        return null;
    }


    // ==========================================
    // CLICK OR LONG CLICK
    // ==========================================

    public JSONObject clickElement(
            String snapshotId,
            int elementId
    ) {

        return performSnapshotAction(
                snapshotId,
                elementId,
                AccessibilityNodeInfo.ACTION_CLICK,
                null
        );
    }


    public JSONObject longClickElement(
            String snapshotId,
            int elementId
    ) {

        return performSnapshotAction(
                snapshotId,
                elementId,
                AccessibilityNodeInfo.ACTION_LONG_CLICK,
                null
        );
    }


    public JSONObject typeText(
            String snapshotId,
            int elementId,
            String text
    ) {

        if (text == null || text.length() > 500) {
            return result(false, "Invalid input text");
        }

        Bundle arguments = new Bundle();

        arguments.putCharSequence(
                AccessibilityNodeInfo
                        .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
        );

        return performSnapshotAction(
                snapshotId,
                elementId,
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                arguments
        );
    }


    public JSONObject scrollScreen(
            String snapshotId,
            int elementId,
            String direction
    ) {

        int action;

        if ("down".equalsIgnoreCase(direction)) {

            action =
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;

        } else if ("up".equalsIgnoreCase(direction)) {

            action =
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;

        } else {

            return result(false, "Invalid scroll direction");
        }

        return performSnapshotAction(
                snapshotId,
                elementId,
                action,
                null
        );
    }


    private JSONObject performSnapshotAction(
            String snapshotId,
            int elementId,
            int action,
            Bundle arguments
    ) {

        AccessibilityNodeInfo node = null;

        boolean attempted = false;

        try {

            if (snapshotId == null
                    || snapshotId.trim().isEmpty()
                    || elementId < 0) {

                return result(
                        false,
                        "Invalid snapshot or element ID"
                );
            }

            ScreenReader reader = new ScreenReader();

            node = reader.resolveElement(
                    snapshotId,
                    elementId
            );

            if (node == null) {

                return result(
                        false,
                        "Element unavailable. Read current screen again"
                );
            }

            if (node.isPassword()
                    || !node.isEnabled()
                    || !node.isVisibleToUser()) {

                return result(
                        false,
                        "Element is protected or unavailable"
                );
            }

            switch (action) {

                case AccessibilityNodeInfo.ACTION_CLICK:

                    if (!node.isClickable()) {

                        return result(
                                false,
                                "Selected element is not clickable"
                        );
                    }

                    break;

                case AccessibilityNodeInfo.ACTION_LONG_CLICK:

                    if (!node.isLongClickable()) {

                        return result(
                                false,
                                "Selected element does not support long click"
                        );
                    }

                    break;

                case AccessibilityNodeInfo.ACTION_SET_TEXT:

                    if (!node.isEditable()) {

                        return result(
                                false,
                                "Selected element is not editable"
                        );
                    }

                    break;

                case AccessibilityNodeInfo.ACTION_SCROLL_FORWARD:
                case AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD:

                    if (!node.isScrollable()) {

                        return result(
                                false,
                                "Selected element is not scrollable"
                        );
                    }

                    break;

                default:

                    return result(
                            false,
                            "Unsupported element action"
                    );
            }

            if (!ScreenReader.validateSnapshot(snapshotId)
                    .optBoolean("success")) {

                return result(
                        false,
                        "Screen changed. Read current screen again"
                );
            }

            boolean supported = false;

            for (AccessibilityNodeInfo.AccessibilityAction item
                    : node.getActionList()) {

                if (item.getId() == action) {

                    supported = true;
                    break;
                }
            }

            if (!supported) {

                return result(
                        false,
                        "Requested action is unavailable"
                );
            }

            attempted = true;

            boolean accepted;

            if (arguments == null) {

                accepted = node.performAction(action);

            } else {

                accepted = node.performAction(
                        action,
                        arguments
                );
            }

            Log.d(
                    TAG,
                    "Snapshot action accepted: " + accepted
            );

            boolean verified = false;

            if (accepted
                    && action == AccessibilityNodeInfo.ACTION_SET_TEXT
                    && arguments != null) {

                verified = verifyTextOutcome(
                        node,
                        arguments.getCharSequence(
                                AccessibilityNodeInfo
                                        .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE
                        )
                );
            }

            return verifiedResult(
                    accepted,
                    verified,
                    !accepted
                            ? "Action rejected"
                            : verified
                                    ? "Text input verified"
                                    : "Action accepted. Outcome not yet verified"
            );

        } catch (Exception e) {

            Log.e(TAG, "Snapshot action failed", e);

            return result(
                    false,
                    "Snapshot action failed"
            );

        } finally {

            if (attempted) {

                ScreenReader.invalidateSnapshot();
            }

            if (node != null) {

                node.recycle();
            }
        }
    }


    public JSONObject clickElement(String target) {

        return performElementAction(
                target,
                AccessibilityNodeInfo.ACTION_CLICK
        );
    }


    public JSONObject longClickElement(String target) {

        return performElementAction(
                target,
                AccessibilityNodeInfo.ACTION_LONG_CLICK
        );
    }


    private JSONObject performElementAction(
            String target,
            int action
    ) {

        if (!isScreenActionAllowed()) {

            return result(
                    false,
                    "Action blocked by screen privacy protection"
            );
        }

        SanaAccessibilityService service = getService();

        if (service == null) {

            return result(false,
                    "Accessibility Service unavailable");
        }

        if (target == null || target.trim().isEmpty()) {

            return result(false, "Element name required");
        }

        AccessibilityNodeInfo root = null;
        AccessibilityNodeInfo current = null;

        try {

            root = service.getRootInActiveWindow();

            if (root == null) {

                return result(false,
                        "Current screen unavailable");
            }

            current = findElement(
                    root,
                    target.trim(),
                    0,
                    new int[]{0}
            );

            if (current == null) {

                return result(false,
                        "Element not found: " + target);
            }

            // Some text elements have a clickable parent.

            for (int i = 0; current != null && i < 8; i++) {

                if (current.isPassword()) {

                    return result(false,
                            "Protected element");
                }

                boolean supported =
                        action == AccessibilityNodeInfo.ACTION_CLICK
                                ? current.isClickable()
                                : current.isLongClickable();

                if (supported
                        && current.isEnabled()
                        && current.isVisibleToUser()) {

                    if (!isScreenActionAllowed()) {

                        return result(
                                false,
                                "Action blocked by screen privacy protection"
                        );
                    }

                    ScreenReader.invalidateSnapshot();

                    boolean accepted =
                            current.performAction(action);

                    return result(
                            accepted,
                            accepted
                                    ? "Element action accepted"
                                    : "Element action failed"
                    );
                }

                AccessibilityNodeInfo parent =
                        current.getParent();

                current.recycle();

                current = parent;
            }

            return result(false,
                    "No actionable element found");

        } catch (Exception e) {

            Log.e(TAG, "Element action failed", e);

            return result(false, "Element action failed");

        } finally {

            if (current != null) {
                current.recycle();
            }

            if (root != null) {
                root.recycle();
            }
        }
    }


    // ==========================================
    // TYPE TEXT INTO FOCUSED INPUT
    // ==========================================

    public JSONObject typeText(String text) {

        if (!isScreenActionAllowed()) {

            return result(
                    false,
                    "Text input blocked by screen privacy protection"
            );
        }

        SanaAccessibilityService service = getService();

        if (service == null) {

            return result(false,
                    "Accessibility Service unavailable");
        }

        if (text == null || text.length() > 500) {

            return result(false, "Invalid input text");
        }

        AccessibilityNodeInfo root = null;
        AccessibilityNodeInfo input = null;

        try {

            root = service.getRootInActiveWindow();

            if (root == null) {

                return result(false,
                        "Current screen unavailable");
            }

            input = root.findFocus(
                    AccessibilityNodeInfo.FOCUS_INPUT
            );

            if (input == null
                    || !input.isEditable()
                    || !input.isEnabled()
                    || !input.isVisibleToUser()) {

                return result(false,
                        "No focused editable input found");
            }

            if (input.isPassword()) {

                return result(false,
                        "Password input is not supported");
            }

            Bundle arguments = new Bundle();

            arguments.putCharSequence(
                    AccessibilityNodeInfo
                            .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text
            );

            if (!isScreenActionAllowed()) {

                return result(
                        false,
                        "Text input blocked by screen privacy protection"
                );
            }

            ScreenReader.invalidateSnapshot();

            boolean accepted = input.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    arguments
            );

            boolean verified =
                    accepted
                            && verifyTextOutcome(
                                    input,
                                    text
                            );

            return verifiedResult(
                    accepted,
                    verified,
                    !accepted
                            ? "Text input failed"
                            : verified
                                    ? "Text input verified"
                                    : "Text input accepted but not verified"
            );

        } catch (Exception e) {

            Log.e(TAG, "Text input failed", e);

            return result(false, "Text input failed");

        } finally {

            if (input != null) {
                input.recycle();
            }

            if (root != null) {
                root.recycle();
            }
        }
    }


    // ==========================================
    // FIND SCROLLABLE ELEMENT
    // ==========================================

    private AccessibilityNodeInfo findScrollable(
            AccessibilityNodeInfo node,
            int depth,
            int[] visited
    ) {

        if (node == null
                || depth > MAX_DEPTH
                || visited[0] >= MAX_NODES) {

            return null;
        }

        visited[0]++;

        if (node.isPassword()) {
            return null;
        }

        if (node.isScrollable()
                && node.isVisibleToUser()
                && node.isEnabled()) {

            return AccessibilityNodeInfo.obtain(node);
        }

        for (int i = 0; i < node.getChildCount(); i++) {

            if (visited[0] >= MAX_NODES) {
                break;
            }

            AccessibilityNodeInfo child =
                    node.getChild(i);

            if (child == null) {
                continue;
            }

            try {

                AccessibilityNodeInfo found =
                        findScrollable(
                                child,
                                depth + 1,
                                visited
                        );

                if (found != null) {
                    return found;
                }

            } finally {

                child.recycle();
            }
        }

        return null;
    }


    // ==========================================
    // SCROLL SCREEN
    // ==========================================

    public JSONObject scrollScreen(String direction) {

        if (!isScreenActionAllowed()) {

            return result(
                    false,
                    "Scrolling blocked by screen privacy protection"
            );
        }

        SanaAccessibilityService service = getService();

        if (service == null) {

            return result(false,
                    "Accessibility Service unavailable");
        }

        int action;

        if ("down".equalsIgnoreCase(direction)) {

            action =
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;

        } else if ("up".equalsIgnoreCase(direction)) {

            action =
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;

        } else {

            return result(false,
                    "Direction must be up or down");
        }

        AccessibilityNodeInfo root = null;
        AccessibilityNodeInfo scrollable = null;

        try {

            root = service.getRootInActiveWindow();

            scrollable = findScrollable(
                    root,
                    0,
                    new int[]{0}
            );

            if (scrollable == null) {

                return result(false,
                        "Scrollable element not found");
            }

            if (!isScreenActionAllowed()) {

                return result(
                        false,
                        "Scrolling blocked by screen privacy protection"
                );
            }

            ScreenReader.invalidateSnapshot();

            boolean accepted =
                    scrollable.performAction(action);

            return result(
                    accepted,
                    accepted
                            ? "Scroll action accepted"
                            : "Unable to scroll further"
            );

        } catch (Exception e) {

            Log.e(TAG, "Scrolling failed", e);

            return result(false, "Scrolling failed");

        } finally {

            if (scrollable != null) {
                scrollable.recycle();
            }

            if (root != null) {
                root.recycle();
            }
        }
    }


    // ==========================================
    // SWIPE SCREEN
    // ==========================================

    public JSONObject swipeScreen(String direction) {

        SanaAccessibilityService service = getService();

        if (service == null) {

            return result(false,
                    "Accessibility Service unavailable");
        }

        if (direction == null) {

            return result(false, "Direction required");
        }

        try {

            int width = service.getResources()
                    .getDisplayMetrics().widthPixels;

            int height = service.getResources()
                    .getDisplayMetrics().heightPixels;

            float startX;
            float startY;
            float endX;
            float endY;

            switch (direction.toLowerCase(Locale.ROOT)) {

                case "up":

                    startX = width * 0.5f;
                    startY = height * 0.75f;
                    endX = width * 0.5f;
                    endY = height * 0.25f;

                    break;

                case "down":

                    startX = width * 0.5f;
                    startY = height * 0.25f;
                    endX = width * 0.5f;
                    endY = height * 0.75f;

                    break;

                case "left":

                    startX = width * 0.8f;
                    startY = height * 0.5f;
                    endX = width * 0.2f;
                    endY = height * 0.5f;

                    break;

                case "right":

                    startX = width * 0.2f;
                    startY = height * 0.5f;
                    endX = width * 0.8f;
                    endY = height * 0.5f;

                    break;

                default:

                    return result(false,
                            "Invalid swipe direction");
            }

            Path path = new Path();

            path.moveTo(startX, startY);
            path.lineTo(endX, endY);

            GestureDescription gesture =
                    new GestureDescription.Builder()
                            .addStroke(
                                    new GestureDescription
                                            .StrokeDescription(
                                            path,
                                            0,
                                            400
                                    )
                            )
                            .build();

            if (!isScreenActionAllowed()) {

                return result(
                        false,
                        "Swipe blocked by screen privacy protection"
                );
            }

            ScreenReader.invalidateSnapshot();

            boolean accepted = service.dispatchGesture(
                    gesture,
                    new AccessibilityService.GestureResultCallback() {

                        @Override
                        public void onCompleted(
                                GestureDescription description
                        ) {

                            Log.d(TAG, "Swipe completed");
                        }

                        @Override
                        public void onCancelled(
                                GestureDescription description
                        ) {

                            Log.d(TAG, "Swipe cancelled");
                        }
                    },
                    handler
            );

            return result(
                    accepted,
                    accepted
                            ? "Swipe requested"
                            : "Swipe rejected"
            );

        } catch (Exception e) {

            Log.e(TAG, "Swipe failed", e);

            return result(false, "Swipe failed");
        }
    }


    // ==========================================
    // GLOBAL AND SYSTEM NAVIGATION
    // ==========================================

    public JSONObject pressBack() {

        return globalAction(
                AccessibilityService.GLOBAL_ACTION_BACK,
                "Back"
        );
    }


    public JSONObject pressHome() {

        return globalAction(
                AccessibilityService.GLOBAL_ACTION_HOME,
                "Home"
        );
    }


    public JSONObject openRecents() {

        return globalAction(
                AccessibilityService.GLOBAL_ACTION_RECENTS,
                "Recent applications"
        );
    }


    public JSONObject openNotifications() {

        return globalAction(
                AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
                "Notifications"
        );
    }


    public JSONObject openQuickSettings() {

        return globalAction(
                AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS,
                "Quick settings"
        );
    }


    public boolean enableVisibleCallSpeaker(Context context) {

        SanaAccessibilityService service = getService();

        if (service == null
                || !SanaFastCall.isCallActive(context)
                || !isScreenActionAllowed()) {

            android.util.Log.w(
                    "SANA_FAST",
                    "Speaker UI unavailable or blocked by privacy policy");

            return false;
        }

        android.view.accessibility.AccessibilityNodeInfo root = null;
        android.view.accessibility.AccessibilityNodeInfo candidate = null;

        java.util.ArrayDeque<
                android.view.accessibility.AccessibilityNodeInfo
                > queue = new java.util.ArrayDeque<>();

        try {

            root = service.getRootInActiveWindow();

            if (root == null || root.getPackageName() == null) {
                return false;
            }

            String pkg = root.getPackageName().toString();

            android.telecom.TelecomManager telecom =
                    (android.telecom.TelecomManager)
                    context.getSystemService(Context.TELECOM_SERVICE);

            if (telecom == null) {
                return false;
            }

            boolean trusted = pkg.equals(
                    telecom.getDefaultDialerPackage()
            );

            if (!trusted) {

                android.content.Intent intent =
                        new android.content.Intent(
                                android.telecom.InCallService.SERVICE_INTERFACE);

                intent.setPackage(pkg);

                for (android.content.pm.ResolveInfo info :
                        context.getPackageManager()
                                .queryIntentServices(intent, 0)) {

                    if (info.serviceInfo == null
                            || info.serviceInfo.applicationInfo == null) {
                        continue;
                    }

                    boolean systemApp =
                            (info.serviceInfo.applicationInfo.flags
                                    & android.content.pm.ApplicationInfo.FLAG_SYSTEM)
                                    != 0;

                    if (systemApp
                            && "android.permission.BIND_INCALL_SERVICE"
                                .equals(info.serviceInfo.permission)) {

                        trusted = true;
                        break;
                    }
                }
            }

            if (!trusted) {

                android.util.Log.w(
                        "SANA_FAST",
                        "Foreground is not verified call interface");

                return false;
            }

            queue.add(android.view.accessibility
                    .AccessibilityNodeInfo.obtain(root));

            int inspected = 0;
            int matches = 0;

            while (!queue.isEmpty() && inspected++ < 250) {

                android.view.accessibility.AccessibilityNodeInfo node =
                        queue.removeFirst();

                try {

                    String text = node.getText() == null
                            ? "" : node.getText().toString()
                                .trim().toLowerCase(java.util.Locale.ROOT);

                    String description =
                            node.getContentDescription() == null
                            ? "" : node.getContentDescription().toString()
                                .trim().toLowerCase(java.util.Locale.ROOT);

                    String state = "";

                    if (android.os.Build.VERSION.SDK_INT >= 30
                            && node.getStateDescription() != null) {

                        state = node.getStateDescription().toString()
                                .trim().toLowerCase(java.util.Locale.ROOT);
                    }

                    boolean speakerLabel =
                            text.equals("speaker")
                            || text.equals("speakerphone")
                            || description.equals("speaker")
                            || description.equals("speakerphone")
                            || description.equals("speaker, off")
                            || description.equals("speaker off")
                            || description.equals("turn on speaker");

                    boolean explicitlyOff =
                            description.equals("turn on speaker")
                            || description.equals("speaker, off")
                            || description.equals("speaker off")
                            || state.equals("off")
                            || (node.isCheckable() && !node.isChecked())
                            || (!node.isSelected()
                                && SanaFastCall.isPrivateCallRoute(context));

                    boolean alreadySelected =
                            node.isChecked()
                            || node.isSelected()
                            || state.equals("on")
                            || description.equals("speaker, on");

                    if (speakerLabel
                            && explicitlyOff
                            && !alreadySelected
                            && node.isClickable()
                            && node.isEnabled()
                            && node.isVisibleToUser()) {

                        matches++;

                        if (candidate == null) {
                            candidate = android.view.accessibility
                                    .AccessibilityNodeInfo.obtain(node);
                        }
                    }

                    for (int i = 0; i < node.getChildCount(); i++) {

                        android.view.accessibility.AccessibilityNodeInfo child =
                                node.getChild(i);

                        if (child != null && queue.size() < 250) {
                            queue.add(child);
                        } else if (child != null) {
                            child.recycle();
                        }
                    }

                } finally {
                    node.recycle();
                }
            }

            if (matches != 1 || candidate == null) {

                android.util.Log.w(
                        "SANA_FAST",
                        "Unique speaker button unavailable");

                return false;
            }

            if (!SanaFastCall.isCallActive(context)
                    || !isScreenActionAllowed()) {
                return false;
            }

            if (SanaFastCall.isSpeakerActive(context)) {
                return true;
            }

            android.view.accessibility.AccessibilityNodeInfo current =
                    service.getRootInActiveWindow();

            if (current == null) {
                return false;
            }

            boolean sameWindow;

            try {

                sameWindow = pkg.contentEquals(
                        current.getPackageName())
                        && current.getWindowId() == root.getWindowId();

            } finally {
                current.recycle();
            }

            if (!sameWindow || !candidate.refresh()) {
                return false;
            }

            if (!candidate.isVisibleToUser()
                    || !candidate.isEnabled()
                    || !candidate.isClickable()
                    || candidate.isSelected()
                    || candidate.isChecked()) {
                return false;
            }

            ScreenReader.invalidateSnapshot();

            boolean accepted = candidate.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);

            android.util.Log.i(
                    "SANA_FAST",
                    "SPEAKER UI ACTION ACCEPTED: " + accepted);

            return accepted;

        } catch (Exception e) {

            android.util.Log.w(
                    "SANA_FAST",
                    "Speaker interface action failed");

            return false;

        } finally {

            while (!queue.isEmpty()) {
                queue.removeFirst().recycle();
            }

            if (candidate != null) {
                candidate.recycle();
            }

            if (root != null) {
                root.recycle();
            }
        }
    }

    private JSONObject globalAction(
            int action,
            String name
    ) {

        SanaAccessibilityService service = getService();

        if (service == null) {

            return result(false,
                    "Accessibility Service unavailable");
        }

        try {

            if (!isScreenActionAllowed()) {

                return result(
                        false,
                        "Navigation blocked by screen privacy protection"
                );
            }

            ScreenReader.invalidateSnapshot();

            boolean accepted =
                    service.performGlobalAction(action);

            return result(
                    accepted,
                    accepted
                            ? name + " action accepted"
                            : name + " action failed"
            );

        } catch (Exception e) {

            Log.e(TAG, "Navigation failed", e);

            return result(false, "Navigation failed");
        }
    }


    // ==========================================
    // STANDARD RESPONSE
    // ==========================================

    private boolean canVerifyElement(
            AccessibilityNodeInfo node
    ) {

        try {

            if (node == null
                    || !isScreenActionAllowed()
                    || !node.refresh()
                    || node.isPassword()
                    || !node.isVisibleToUser()
                    || !node.isEnabled()) {

                return false;
            }

            SanaAccessibilityService service =
                    getService();

            if (service == null) {
                return false;
            }

            AccessibilityNodeInfo root =
                    service.getRootInActiveWindow();

            if (root == null) {
                return false;
            }

            try {

                CharSequence packageName =
                        node.getPackageName();

                CharSequence activePackage =
                        root.getPackageName();

                return packageName != null
                        && activePackage != null
                        && packageName.toString().contentEquals(
                                activePackage
                        )
                        && node.getWindowId()
                                == root.getWindowId()
                        && isScreenActionAllowed();

            } finally {

                root.recycle();
            }

        } catch (Exception e) {

            return false;
        }
    }

    private boolean verifyTextOutcome(
            AccessibilityNodeInfo node,
            CharSequence expectedText
    ) {

        try {

            if (expectedText == null
                    || !canVerifyElement(node)
                    || !node.isEditable()) {

                return false;
            }

            CharSequence actualText =
                    node.getText();

            if (actualText == null) {

                return false;
            }

            return expectedText.toString()
                    .contentEquals(actualText);

        } catch (Exception e) {

            return false;
        }
    }

    public JSONObject verifyExpectedElementState(
            String snapshotId,
            int elementId,
            String property,
            boolean expectedValue
    ) {

        if (!"checked".equals(property)
                && !"selected".equals(property)) {

            return result(
                    false,
                    "Unsupported verification property"
            );
        }

        AccessibilityNodeInfo node = null;

        try {

            ScreenReader reader = new ScreenReader();

            node = reader.resolveElement(
                    snapshotId,
                    elementId
            );

            if (!canVerifyElement(node)) {

                return result(
                        false,
                        "Element unavailable for verification"
                );
            }

            boolean actualValue;

            if ("checked".equals(property)) {

                if (!node.isCheckable()) {

                    return result(
                            false,
                            "Element does not expose a checked state"
                    );
                }

                actualValue = node.isChecked();

            } else {

                actualValue = node.isSelected();
            }

            if (!isScreenActionAllowed()) {

                return result(
                        false,
                        "Verification blocked by screen privacy protection"
                );
            }

            boolean matched =
                    actualValue == expectedValue;

            JSONObject response = result(
                    matched,
                    matched
                            ? "Expected element state verified"
                            : "Expected element state not matched"
            );

            response.put(
                    "outcome_verified",
                    matched
            );

            response.put(
                    "verification_status",
                    matched
                            ? "verified"
                            : "not_matched"
            );

            response.put(
                    "property",
                    property
            );

            response.put(
                    "expected_value",
                    expectedValue
            );

            response.put(
                    "actual_value",
                    actualValue
            );

            return response;

        } catch (Exception e) {

            return result(
                    false,
                    "Element state verification failed"
            );

        } finally {

            if (node != null) {
                node.recycle();
            }
        }
    }

    private JSONObject verifiedResult(
            boolean accepted,
            boolean verified,
            String message
    ) {

        JSONObject response =
                result(accepted, message);

        try {

            response.put(
                    "outcome_verified",
                    accepted && verified
            );

            response.put(
                    "action_accepted",
                    accepted
            );

            response.put(
                    "verification_status",
                    !accepted
                            ? "rejected"
                            : verified
                                    ? "verified"
                                    : "unverified"
            );

        } catch (Exception e) {

            return result(
                    accepted,
                    "Verification result unavailable"
            );
        }

        return response;
    }

    private JSONObject result(
            boolean success,
            String message
    ) {

        JSONObject response = new JSONObject();

        try {

            response.put("success", success);
            response.put("message", message);
            response.put("outcome_verified", false);

        } catch (Exception e) {

            Log.e(TAG, "JSON response failed", e);
        }

        return response;
    }
}
