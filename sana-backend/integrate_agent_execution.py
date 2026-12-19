from pathlib import Path
from datetime import datetime
import shutil

root = Path("..").resolve()

java = root / "app/src/main/java/com/sana/assistant"

paths = {
    "agent": java / "SanaAgent.java",
    "engine": java / "SanaVoiceEngine.java",
    "tools": Path("device_tools.py"),
    "bridge": Path("device_bridge.py"),
    "backend": Path("live_backend.py")
}

sources = {
    key: path.read_text(encoding="utf-8-sig")
    for key, path in paths.items()
}

def replace_once(key, old, new):
    source = sources[key]

    if source.count(old) != 1:
        raise RuntimeError(
            f"Anchor mismatch in {key}: {old[:80]}"
        )

    sources[key] = source.replace(old, new, 1)


# ==========================================
# SANA AGENT - BOUNDED SCROLL EXECUTION
# ==========================================

replace_once(
    "agent",
    "    synchronized boolean recordCompletedStep",
    '''
    public synchronized JSONObject executeStep(
            String taskId,
            String direction
    ) {

        if (!isActiveTask(taskId)) {
            return result(false, "No valid active task");
        }

        if (!"up".equals(direction)
                && !"down".equals(direction)) {
            return result(false, "Invalid scroll direction");
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {
                return result(false, "Screen access blocked");
            }

            JSONObject arguments = new JSONObject();

            arguments.put("direction", direction);

            // Count attempts to enforce the task limit.
            completedSteps++;

            JSONObject actionResult =
                    deviceController.execute(
                            "swipe",
                            arguments
                    );

            boolean accepted =
                    actionResult.optBoolean("success", false);

            JSONObject response = result(
                    accepted,
                    accepted
                        ? "Scroll gesture accepted"
                        : "Scroll gesture rejected"
            );

            response.put("outcome_verified", false);

            response.put(
                    "remaining_steps",
                    Math.max(0, MAX_STEPS - completedSteps)
            );

            return response;

        } catch (Exception e) {

            return result(false, "Scroll execution failed");
        }
    }

    synchronized boolean recordCompletedStep'''
)


# ==========================================
# ANDROID VOICE ENGINE
# ==========================================

replace_once(
    "engine",
    '                case "agent_get_status":',
    '''                case "agent_execute_step":

                    if (arguments.length() != 2
                            || !(arguments.opt("task_id")
                                instanceof String)
                            || !(arguments.opt("direction")
                                instanceof String)) {

                        return deviceError(
                                "Invalid execution arguments"
                        );
                    }

                    return sanaAgent.executeStep(
                            arguments.getString("task_id"),
                            arguments.getString("direction")
                    );

                case "agent_get_status":'''
)

replace_once(
    "engine",
    '|| "agent_get_status".equals(action)',
    '''|| "agent_execute_step".equals(action)
                    || "agent_get_status".equals(action)'''
)


# ==========================================
# GEMINI TOOL DECLARATION
# ==========================================

replace_once(
    "tools",
    "AGENT_DECLARATIONS = [",
    '''AGENT_DECLARATIONS = [

    types.FunctionDeclaration(
        name="agent_execute_step",
        description=(
            "Request one vertical screen swipe within "
            "an active user-requested scrolling task. "
            "Never use for unrelated tasks."
        ),
        parameters={
            "type": "OBJECT",
            "properties": {
                "task_id": {
                    "type": "STRING"
                },
                "direction": {
                    "type": "STRING",
                    "enum": ["up", "down"]
                }
            },
            "required": ["task_id", "direction"]
        }
    ),
'''
)

replace_once(
    "tools",
    '    if action == "agent_start_task":',
    '''    if action == "agent_execute_step":

        from uuid import UUID

        if set(arguments) != {"task_id", "direction"}:
            return "Invalid execution arguments"

        if arguments["direction"] not in ("up", "down"):
            return "Invalid scroll direction"

        try:
            UUID(arguments["task_id"])
        except (ValueError, TypeError, AttributeError):
            return "Invalid task identifier"

        return None

    if action == "agent_start_task":'''
)


# ==========================================
# RESPONSE VALIDATION
# ==========================================

replace_once(
    "bridge",
    '                "agent_cancel_task": set()',
    '''                "agent_execute_step": {
                    "outcome_verified",
                    "remaining_steps"
                },
                "agent_cancel_task": set()'''
)

replace_once(
    "bridge",
    "            return dict(result)",
    '''            if "outcome_verified" in result:
                if result["outcome_verified"] is not False:
                    return self.error(
                        "Invalid gesture verification status"
                    )

            return dict(result)'''
)


# ==========================================
# LIVE BACKEND INSTRUCTIONS
# ==========================================

replace_once(
    "backend",
    """Screen inspection and action execution remain
unavailable to remote AI tools at this point.""",
    """Raw screen inspection remains unavailable.

For an explicit user request to scroll the screen:

1. Initialize a task using agent_start_task.
2. Retrieve the returned task_id.
3. Call agent_execute_step with that task_id
   and the requested swipe direction.
4. Wait for the actual result.
5. Cancel the task after the requested gesture.

For scrolling down through content, use an upward
finger swipe. For scrolling up through content,
use a downward finger swipe.

Perform only one gesture per explicit request.
Never automatically retry a timed-out gesture.

A gesture being accepted does not prove that
the visible content actually moved.

Do not use this function for clicking, typing,
sending messages or other unrelated actions."""
)


# ==========================================
# VALIDATE AND BACKUP
# ==========================================

for key in ("tools", "bridge", "backend"):
    compile(sources[key], str(paths[key]), "exec")

backup = Path(
    "backup_stage9_execution_" +
    datetime.now().strftime("%Y%m%d_%H%M%S")
)

backup.mkdir()

for key, path in paths.items():
    shutil.copy2(path, backup / path.name)

for key, path in paths.items():
    path.write_text(sources[key], encoding="utf-8")

print("SANA AGENT SCROLL EXECUTION CONNECTED")
print("PYTHON SYNTAX VALIDATION PASSED")
print("BACKUP CREATED:", backup)

