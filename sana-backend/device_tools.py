
from google.genai import types


# ==========================================
# READ-ONLY DEVICE FUNCTIONS
# ==========================================

READ_ONLY_FUNCTIONS = {
    "get_battery":
        "Get the actual current battery percentage.",

    "get_current_time":
        "Get the actual current local time and timezone.",

    "get_current_date":
        "Get the current date, day, month and year.",

    "get_battery_temperature":
        "Get battery temperature in degrees Celsius.",

    "get_charging_status":
        "Check whether the phone is charging or fully charged.",

    "get_storage":
        "Get total, used and available internal storage.",

    "get_volume":
        "Get the current media volume percentage.",

    "get_brightness":
        "Get stored screen brightness and brightness mode."
}


READ_ONLY_DECLARATIONS = [
    types.FunctionDeclaration(
        name=name,
        description=description
    )
    for name, description in READ_ONLY_FUNCTIONS.items()
]


# ==========================================
# APPLICATION CONTROL
# ==========================================

APPLICATION_DECLARATIONS = [

    types.FunctionDeclaration(
        name="play_media",
        description=(
            "Request direct media playback in an installed "
            "application using Android's standard playback capability. "
            "Use the complete requested song, artist, genre or media query. "
            "Do not open the app first. "
            "A dispatched request does not prove playback started."
        ),
        parameters={
            "type": "OBJECT",
            "properties": {
                "app_name": {"type": "STRING"},
                "query": {"type": "STRING"}
            },
            "required": ["app_name", "query"]
        }
    ),


    types.FunctionDeclaration(
        name="close_app",
        description=(
            "Leave the named installed application and return "
            "to Android Home. Only use when the user explicitly "
            "requests closing that application. Do not force-stop "
            "applications or close the assistant conversation."
        ),
        parameters={
            "type": "OBJECT",
            "properties": {
                "app_name": {"type": "STRING"}
            },
            "required": ["app_name"]
        }
    ),

    types.FunctionDeclaration(
        name="open_app",

        description=(
            "Request to open an installed Android application "
            "using its application name. "
            "Direct application opening is allowed. "
            "Do not guess package names."
        ),

        parameters={
            "type": "OBJECT",

            "properties": {

                "app_name": {
                    "type": "STRING",

                    "description": (
                        "Application name, for example "
                        "WhatsApp, YouTube, Chrome or Settings."
                    )
                }
            },

            "required": ["app_name"]
        }
    )
]


# ==========================================
# NATIVE DEVICE CONTROL
# ==========================================

CONTROL_DECLARATIONS = [

    types.FunctionDeclaration(
        name="set_volume",
        description="Set the phone media volume.",
        parameters={
            "type": "OBJECT",
            "properties": {
                "percentage": {
                    "type": "INTEGER",
                    "minimum": 0,
                    "maximum": 100
                }
            },
            "required": ["percentage"]
        }
    ),

    types.FunctionDeclaration(
        name="adjust_volume",
        description="Increase or decrease media volume.",
        parameters={
            "type": "OBJECT",
            "properties": {
                "direction": {
                    "type": "STRING",
                    "enum": ["up", "down"]
                }
            },
            "required": ["direction"]
        }
    ),

    types.FunctionDeclaration(
        name="set_flashlight",
        description="Turn the phone flashlight on or off.",
        parameters={
            "type": "OBJECT",
            "properties": {
                "enabled": {
                    "type": "BOOLEAN"
                }
            },
            "required": ["enabled"]
        }
    ),

    types.FunctionDeclaration(
        name="set_brightness",
        description="Change the phone screen brightness.",
        parameters={
            "type": "OBJECT",
            "properties": {
                "percentage": {
                    "type": "INTEGER",
                    "minimum": 0,
                    "maximum": 100
                }
            },
            "required": ["percentage"]
        }
    )
]


# ==========================================
# DEVICE FUNCTION REGISTRY
# ==========================================


AGENT_DECLARATIONS = [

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
} | {
    "agent_screen_step",
    "agent_observe_screen",
    "agent_approve_sequence"
}


def validate_agent_arguments(action, arguments):

    if not isinstance(arguments, dict):
        return "Invalid agent arguments"



    # SANA_SEQUENCE_VALIDATION_V1
    if action == "agent_approve_sequence":

        from uuid import UUID

        if set(arguments) != {
            "task_id", "package_name", "actions"
        }:
            return "Invalid sequence arguments"

        task_id = arguments["task_id"]
        package = arguments["package_name"]
        actions = arguments["actions"]

        if not isinstance(task_id, str) or len(task_id) != 36:
            return "Invalid task identifier"

        try:
            UUID(task_id)
        except (ValueError, TypeError, AttributeError):
            return "Invalid task identifier"

        if (
            not isinstance(package, str)
            or not package.strip()
            or len(package) > 250
            or package == "com.sana.assistant"
        ):
            return "Invalid application scope"

        if (
            not isinstance(actions, list)
            or not 1 <= len(actions) <= 15
        ):
            return "Invalid sequence length"

        for step in actions:

            if not isinstance(step, dict):
                return "Invalid sequence step"

            operation = step.get("operation")

            if operation not in (
                "click_element", "type_text"
            ):
                return "Unsupported sequence operation"

            fields = {"operation", "target"}

            if operation == "type_text":
                fields.add("text")

            if set(step) != fields:
                return "Invalid sequence fields"

            target = step.get("target")

            if (
                not isinstance(target, str)
                or not target.strip()
                or len(target) > 200
                or any(ord(c) < 32 for c in target)
            ):
                return "Invalid sequence target"

            if operation == "type_text":

                text = step.get("text")

                if (
                    not isinstance(text, str)
                    or not text.strip()
                    or len(text) > 500
                ):
                    return "Invalid sequence input"

        return None

    if action == "agent_observe_screen":
        from uuid import UUID

        if set(arguments) != {"task_id"}:
            return "Invalid observation arguments"

        try:
            UUID(arguments["task_id"])
        except (ValueError, TypeError, AttributeError):
            return "Invalid task identifier"

        return None

    if action == "agent_screen_step":

        from uuid import UUID

        operation = arguments.get("operation")

        if operation not in ("click_element", "type_text"):
            return "Invalid screen operation"

        fields = {
            "task_id", "package_name",
            "operation", "target"
        }

        if operation == "type_text":
            fields.add("text")

        if set(arguments) != fields:
            return "Invalid screen arguments"

        limits = {
            "task_id": 36,
            "package_name": 250,
            "operation": 30,
            "target": 200,
            "text": 500
        }

        for key, value in arguments.items():
            if (
                not isinstance(value, str)
                or not value.strip()
                or len(value) > limits[key]
            ):
                return "Invalid screen argument"

        try:
            UUID(arguments["task_id"])
        except (ValueError, TypeError):
            return "Invalid task identifier"

        return None

    if action == "agent_execute_step":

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


DEVICE_FUNCTIONS = (
    READ_ONLY_DECLARATIONS
    + APPLICATION_DECLARATIONS
    + CONTROL_DECLARATIONS
    + AGENT_DECLARATIONS
)


ALLOWED_ACTIONS = {
    function.name
    for function in DEVICE_FUNCTIONS
}


READ_ONLY_ACTIONS = set(
    READ_ONLY_FUNCTIONS.keys()
)


APPLICATION_ACTIONS = {
    function.name
    for function in APPLICATION_DECLARATIONS
}


CONTROL_ACTIONS = {
    function.name
    for function in CONTROL_DECLARATIONS
}


ACTIVE_ACTIONS = (
    READ_ONLY_ACTIONS
    | APPLICATION_ACTIONS
    | AGENT_ACTIONS
)


# ==========================================
# DYNAMIC TOOL SELECTION
# ==========================================

def get_device_tools(
    read_only=True,
    allow_app_launch=False
):

    declarations = list(READ_ONLY_DECLARATIONS)

    declarations.append(
        types.FunctionDeclaration(
            name="agent_execute_plan",
            description=(
                "Execute a dynamically planned user task in any supported application. "
                "Use goal and steps for multi-step application interaction. "
                "Each step must contain only its required fields. "
                "open_app requires action and app_name. "
                "wait requires action and seconds. "
                "click_element requires action and target. "
                "type_text requires action, target and text. "
                "For dynamic plans, supply only goal and steps at the top level. "
                "Do not include unused fields or null values. "
                "For standalone scrolling, supply direction and optional app_name. "
                "Never mix the two formats. "
                "Do not repeat failed plans automatically."
            ),
            parameters={
                "type": "OBJECT",
                "properties": {
                    "goal": {
                        "type": "STRING"
                    },
                    "steps": {
                        "type": "ARRAY",
                        "items": {
                            "type": "OBJECT",
                            "properties": {
                                "action": {
                                    "type": "STRING",
                                    "enum": [
                                        "open_app",
                                        "wait",
                                        "click_element",
                                        "type_text"
                                    ]
                                },
                                "app_name": {
                                    "type": "STRING"
                                },
                                "target": {
                                    "type": "STRING"
                                },
                                "text": {
                                    "type": "STRING"
                                },
                                "seconds": {
                                    "type": "NUMBER",
                                    "description": (
                                        "Requested waiting duration in seconds"
                                    )
                                }
                            },
                            "required": ["action"]
                        }
                    },
                    "app_name": {
                        "type": "STRING"
                    },
                    "direction": {
                        "type": "STRING",
                        "enum": ["up", "down"]
                    }
                }
            }
        )
    )


    declarations.append(
        types.FunctionDeclaration(
            name="agent_adaptive_task",
            description=(
                "Complete a user-requested task using real-time "
                "approved screen observation and dynamic reasoning. "
                "Use for interaction inside any supported app. "
                "Provide the full user goal, not just app opening. "
                "Use an empty app_name for the current screen."
            ),
            parameters={
                "type": "OBJECT",
                "properties": {
                    "goal": {"type": "STRING"},
                    "app_name": {"type": "STRING"}
                },
                "required": ["goal", "app_name"]
            }
        )
    )

    if allow_app_launch:

        declarations += APPLICATION_DECLARATIONS

    if not read_only:

        declarations += CONTROL_DECLARATIONS

    return [

        types.Tool(
            function_declarations=declarations
        )

    ]


# ==========================================
# ACTION AUTHORIZATION
# ==========================================

def is_action_allowed(
    action,
    owner_verified=False,
    allow_app_launch=False
):

    if action in READ_ONLY_ACTIONS:

        return True

    if action in APPLICATION_ACTIONS:

        # Permission for direct application opening.
        # This is not owner authentication.

        return allow_app_launch is True

    if action in AGENT_ACTIONS:
        return True

    if action in CONTROL_ACTIONS:

        return owner_verified is True

    return False


# ==========================================
# REGISTRY VERIFICATION
# ==========================================

if __name__ == "__main__":

    print("=" * 50)

    print("SANA DEVICE TOOL MANAGER V4")

    print("=" * 50)

    print("\nREAD-ONLY FUNCTIONS")

    for function in READ_ONLY_DECLARATIONS:

        print("[AVAILABLE]", function.name)

    print("\nAPPLICATION FUNCTIONS")

    for function in APPLICATION_DECLARATIONS:

        print("[DIRECT LAUNCH]", function.name)

    print("\nNATIVE CONTROL FUNCTIONS")

    for function in CONTROL_DECLARATIONS:

        print("[AUTH REQUIRED]", function.name)

    print("\nTotal registered functions:",
          len(DEVICE_FUNCTIONS))

    print("Active functions:",
          len(ACTIVE_ACTIONS))

    print("\nAUTHORIZATION CHECK")

    print(
        "Battery:",
        is_action_allowed("get_battery")
    )

    print(
        "Application launch request:",
        is_action_allowed(
            "open_app",
            allow_app_launch=True
        )
    )

    print(
        "Volume without authentication:",
        is_action_allowed("set_volume")
    )

    print("\nDEVICE TOOL MANAGER READY")
