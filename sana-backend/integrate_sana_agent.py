from pathlib import Path
from datetime import datetime
import shutil

files = {
    name: Path(name).read_text(encoding="utf-8-sig")
    for name in (
        "device_tools.py",
        "device_bridge.py",
        "live_backend.py"
    )
}

def replace_once(source, old, new):
    if source.count(old) != 1:
        raise RuntimeError("Source anchor mismatch: " + old[:80])
    return source.replace(old, new, 1)


# ==========================================
# DEVICE TOOLS
# ==========================================

code = files["device_tools.py"]

anchor = "DEVICE_FUNCTIONS = ("

addition = '''
AGENT_DECLARATIONS = [
    types.FunctionDeclaration(
        name="agent_start_task",
        description=(
            "Initialize a local task requested by the user. "
            "Initialization does not execute the task."
        ),
        parameters={
            "type": "OBJECT",
            "properties": {
                "goal": {
                    "type": "STRING",
                    "description": "User requested task"
                }
            },
            "required": ["goal"]
        }
    ),

    types.FunctionDeclaration(
        name="agent_get_status",
        description="Check the current local agent task status."
    ),

    types.FunctionDeclaration(
        name="agent_cancel_task",
        description="Cancel the current local agent task."
    )
]

AGENT_ACTIONS = {
    function.name
    for function in AGENT_DECLARATIONS
}


def validate_agent_arguments(action, arguments):

    if not isinstance(arguments, dict):
        return "Invalid agent arguments"

    if action == "agent_start_task":

        goal = arguments.get("goal")

        if (
            set(arguments) != {"goal"}
            or not isinstance(goal, str)
            or not goal.strip()
            or len(goal) > 1000
        ):
            return "Invalid task goal"

        return None

    if action in {
        "agent_get_status",
        "agent_cancel_task"
    }:
        if arguments:
            return "Unexpected agent arguments"

        return None

    return "Unsupported agent action"


'''

code = replace_once(
    code,
    anchor,
    addition + anchor
)

code = replace_once(
    code,
    "+ CONTROL_DECLARATIONS\n)",
    "+ CONTROL_DECLARATIONS\n"
    "    + AGENT_DECLARATIONS\n)"
)

code = replace_once(
    code,
    "| APPLICATION_ACTIONS\n)",
    "| APPLICATION_ACTIONS\n"
    "    | AGENT_ACTIONS\n)"
)

code = replace_once(
    code,
    "declarations = list(READ_ONLY_DECLARATIONS)",
    "declarations = list(READ_ONLY_DECLARATIONS)\n"
    "    declarations += AGENT_DECLARATIONS"
)

code = replace_once(
    code,
    "    if action in CONTROL_ACTIONS:",
    "    if action in AGENT_ACTIONS:\n"
    "        return True\n\n"
    "    if action in CONTROL_ACTIONS:"
)

files["device_tools.py"] = code


# ==========================================
# DEVICE BRIDGE
# ==========================================

code = files["device_bridge.py"]

code = replace_once(
    code,
    "from device_tools import ACTIVE_ACTIONS",
    """from device_tools import (
    ACTIVE_ACTIONS,
    AGENT_ACTIONS,
    validate_agent_arguments
)"""
)

code = replace_once(
    code,
    '        if action == "open_app":',
    '''        if action in AGENT_ACTIONS:

            error = validate_agent_arguments(
                action, arguments
            )

            if error:
                return self.error(error)

        elif action == "open_app":'''
    if code.count('        if action == "open_app":') == 1
    else '        if action == "open_app":'
) if code.count('        if action == "open_app":') == 1 else code

anchor = '        if action == "open_app":\n\n            app_name'

code = replace_once(
    code,
    anchor,
    '''        if action in AGENT_ACTIONS:

            error = validate_agent_arguments(
                action, arguments
            )

            if error:
                return self.error(error)

        elif action == "open_app":

            app_name'''
)

anchor = "        allowed_fields = set(self.COMMON_FIELDS)"

addition = '''
        if action in AGENT_ACTIONS:

            fields = {
                "agent_start_task": {
                    "task_id", "max_steps"
                },
                "agent_get_status": {
                    "completed_steps",
                    "remaining_steps",
                    "step_limit_reached"
                },
                "agent_cancel_task": set()
            }

            allowed = self.COMMON_FIELDS | fields[action]

            if set(result) - allowed:
                return self.error(
                    "Unexpected agent response fields"
                )

            for key in (
                "max_steps",
                "completed_steps",
                "remaining_steps"
            ):
                if key in result:
                    if (
                        type(result[key]) is not int
                        or not 0 <= result[key] <= 15
                    ):
                        return self.error(
                            "Invalid agent step count"
                        )

            if "task_id" in result:
                from uuid import UUID

                try:
                    UUID(result["task_id"])
                except (ValueError, TypeError, AttributeError):
                    return self.error("Invalid task identifier")

            if "step_limit_reached" in result:
                if type(result["step_limit_reached"]) is not bool:
                    return self.error("Invalid task status")

            return dict(result)

'''

code = replace_once(
    code,
    anchor,
    addition + anchor
)

files["device_bridge.py"] = code


# ==========================================
# LIVE BACKEND
# ==========================================

code = files["live_backend.py"]

code = replace_once(
    code,
    "    ACTIVE_ACTIONS,\n",
    "    ACTIVE_ACTIONS,\n"
    "    AGENT_ACTIONS,\n"
    "    validate_agent_arguments,\n"
)

code = replace_once(
    code,
    "def validate_action(action, arguments):",
    """def validate_action(action, arguments):

    if action in AGENT_ACTIONS:
        return validate_agent_arguments(
            action, arguments
        )
"""
)

code = replace_once(
    code,
    "SYSTEM_INSTRUCTIONS = \"\"\"",
    '''SYSTEM_INSTRUCTIONS = """

AGENT TASK MANAGEMENT:

SanaAgent is available for task initialization,
status checking and cancellation.

Use agent_start_task only when the user explicitly
requests a task requiring in-app automation.

Task initialization is not task execution.

Never claim that clicking, typing, scrolling,
playing a song or sending a message was completed
merely because a task was initialized.

Use agent_get_status when asked about task progress.

Use agent_cancel_task when the user requests
cancellation.

Screen inspection and action execution remain
unavailable to remote AI tools at this point.

Never invent an action result.

Normal application opening remains available
through open_app without manual confirmation.

'''
)

files["live_backend.py"] = code


# ==========================================
# VALIDATE BEFORE SAVING
# ==========================================

for name, source in files.items():
    compile(source, name, "exec")

backup = Path(
    "backup_stage9_agent_" +
    datetime.now().strftime("%Y%m%d_%H%M%S")
)

backup.mkdir()

for name in files:
    shutil.copy2(name, backup / name)

for name, source in files.items():
    Path(name).write_text(source, encoding="utf-8")

print("SANA AGENT BACKEND CONNECTED")
print("PYTHON SYNTAX VALIDATION PASSED")
print("BACKUP CREATED:", backup)

