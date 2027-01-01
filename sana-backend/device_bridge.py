import asyncio
from uuid import uuid4

from device_tools import (
    ACTIVE_ACTIONS,
    AGENT_ACTIONS,
    validate_agent_arguments
)


class DeviceBridge:

    MAX_MESSAGE_LENGTH = 1000

    COMMON_FIELDS = {
        "success",
        "message"
    }

    APPLICATION_FIELDS = {
        "app_name",
        "package_name",
        "launch_method",
        "launch_requested",
        "launch_verified",
        "ambiguous",
        "candidates"
    }

    def __init__(self, websocket):

        self.websocket = websocket
        self.pending_actions = {}

    @staticmethod
    def error(message):

        return {
            "success": False,
            "message": message
        }

    async def execute(self, action, arguments=None):

        if not isinstance(action, str):

            return self.error(
                "Invalid device action"
            )

        if action not in ACTIVE_ACTIONS:

            return self.error(
                "Device action is not currently authorized"
            )

        if arguments is None:
            arguments = {}

        if not isinstance(arguments, dict):

            return self.error(
                "Invalid device arguments"
            )

        if action in AGENT_ACTIONS:

            error = validate_agent_arguments(
                action, arguments
            )

            if error:
                return self.error(error)

        elif action == "play_media":

            if set(arguments) != {"app_name", "query"}:
                return self.error("Invalid media arguments")

            for key, limit in (
                ("app_name", 100),
                ("query", 500)
            ):
                value = arguments.get(key)

                if (
                    not isinstance(value, str)
                    or not value.strip()
                    or len(value) > limit
                ):
                    return self.error("Invalid media arguments")

        elif action in {"open_app", "close_app"}:

            app_name = arguments.get("app_name")

            if (
                set(arguments) != {"app_name"}
                or not isinstance(app_name, str)
                or not app_name.strip()
                or len(app_name.strip()) > 100
            ):

                return self.error(
                    "Invalid application arguments"
                )

            arguments = {
                "app_name": app_name.strip()
            }

        elif arguments:

            return self.error(
                "This action requires no arguments"
            )

        request_id = str(uuid4())

        future = (
            asyncio.get_running_loop()
            .create_future()
        )

        self.pending_actions[request_id] = {
            "action": action,
            "future": future
        }

        try:

            print("Device action requested:", action)

            await self.websocket.send_json({
                "type": "device_action",
                "request_id": request_id,
                "action": action,
                "arguments": arguments
            })

            result = await asyncio.wait_for(
                future,
                timeout=30 if action in {
                    "agent_screen_step",
                    "agent_observe_screen",
                    "agent_approve_sequence"
                } else 10
            )

            print(
                "Device action completed:",
                action,
                "| Success:",
                result.get("success", False)
            )

            if action == "agent_execute_step":
                if not result.get("success", False):
                    message = result.get("message", "")
                    safe_messages = {
                        "No valid active task",
                        "Invalid scroll direction",
                        "Screen access blocked",
                        "Scroll gesture rejected",
                        "Scroll execution failed",
                        "Invalid execution arguments",
                        "Invalid gesture verification status"
                    }

                    print(
                        "SCROLL FAILURE REASON:",
                        message if message in safe_messages
                        else "Other execution or response validation error",
                        flush=True
                    )

            return result

        except asyncio.TimeoutError:

            return self.error(
                "Device response timed out. "
                "Action outcome is unknown."
            )

        except Exception as e:

            print(
                "Device bridge error:",
                type(e).__name__
            )

            return self.error(
                "Device communication failed"
            )

        finally:

            self.pending_actions.pop(
                request_id,
                None
            )

    def validate_response(self, action, result):

        if not isinstance(result, dict):

            return self.error(
                "Invalid device response"
            )

        if type(result.get("success")) is not bool:

            return self.error(
                "Invalid response status"
            )

        message = result.get("message")

        if (
            not isinstance(message, str)
            or len(message) > self.MAX_MESSAGE_LENGTH
        ):

            return self.error(
                "Invalid response message"
            )




        # SANA_SEQUENCE_BRIDGE_V1
        if action == "agent_approve_sequence":

            if set(result) != {"success", "message"}:
                return self.error("Invalid sequence approval response")

            if result["success"] is not True:
                return self.error(result["message"])

            if result["message"] != "Action sequence approved":
                return self.error("Sequence approval not confirmed")

            return {
                "success": True,
                "message": "Action sequence approved"
            }

        if action == "agent_observe_screen":

            if result["success"] is False:
                return self.error(result["message"])

            if set(result) != {
                "success", "message", "package_name", "elements"
            }:
                return self.error("Invalid observation response")

            package = result["package_name"]
            elements = result["elements"]

            if not isinstance(package, str) or not 0 < len(package) <= 250:
                return self.error("Invalid application identity")

            if not isinstance(elements, list) or len(elements) > 80:
                return self.error("Invalid screen elements")

            for item in elements:
                if not isinstance(item, dict) or set(item) != {
                    "text", "description", "clickable",
                    "editable", "selected",
                    "element_id", "click_target_id"
                }:
                    return self.error("Invalid screen element")

                for key in ("element_id", "click_target_id"):
                    if type(item[key]) is not int:
                        return self.error("Invalid element identity")

                for key in ("text", "description"):
                    if not isinstance(item[key], str) or len(item[key]) > 200:
                        return self.error("Invalid screen text")

                for key in ("clickable", "editable", "selected"):
                    if type(item[key]) is not bool:
                        return self.error("Invalid element state")

                # Task-authorized editable observation.
                # Editable values must never become click targets.
                if item["editable"] and (
                    item["clickable"]
                    or item["click_target_id"] != -1
                    or item["description"]
                ):
                    return self.error("Invalid editable observation")

            return dict(result)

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
                "agent_execute_step": {
                    "outcome_verified",
                    "remaining_steps"
                },
                "agent_screen_step": {
                    "outcome_verified",
                    "remaining_steps"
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

            if "outcome_verified" in result:
                if (
                    type(result["outcome_verified"]) is not bool
                    or (
                        action == "agent_execute_step"
                        and result["outcome_verified"] is not False
                    )
                ):
                    return self.error(
                        "Invalid gesture verification status"
                    )

            return dict(result)

        if action == "play_media":

            if not result.get("success"):
                if set(result) != self.COMMON_FIELDS:
                    return self.error("Invalid media failure response")
                return dict(result)

            expected = self.COMMON_FIELDS | {
                "app_name",
                "package_name",
                "dispatch_accepted",
                "outcome_verified"
            }

            if set(result) != expected:
                return self.error("Invalid media response")

            if (
                result["dispatch_accepted"] is not True
                or result["outcome_verified"] is not False
            ):
                return self.error("Invalid media verification status")

            for key in ("app_name", "package_name"):
                if (
                    not isinstance(result[key], str)
                    or len(result[key]) > 250
                ):
                    return self.error("Invalid application identity")

            return dict(result)

        if action == "close_app":

            if set(result) - {
                "success", "message", "outcome_verified"
            }:
                return self.error("Invalid close response")

            verified = result.get("outcome_verified", False)

            if type(verified) is not bool:
                return self.error("Invalid verification status")

            if result["success"] and not verified:
                return self.error("Application closure not verified")

            return dict(result)

        allowed_fields = set(self.COMMON_FIELDS)

        if action == "open_app":

            allowed_fields.update(
                self.APPLICATION_FIELDS
            )

        unexpected_fields = (
            set(result) - allowed_fields
        )

        if unexpected_fields:

            print(
                "Device response rejected:",
                action,
                "| Unexpected fields"
            )

            return self.error(
                "Device response rejected by privacy policy"
            )

        for key in (
            "app_name",
            "package_name",
            "launch_method"
        ):

            if key in result:

                if (
                    not isinstance(result[key], str)
                    or len(result[key]) > 250
                ):

                    return self.error(
                        "Invalid application response"
                    )

        for key in (
            "launch_requested",
            "launch_verified",
            "ambiguous"
        ):

            if key in result:

                if type(result[key]) is not bool:

                    return self.error(
                        "Invalid application status"
                    )

        if "candidates" in result:

            candidates = result["candidates"]

            if (
                not isinstance(candidates, list)
                or len(candidates) > 100
                or any(
                    not isinstance(item, str)
                    or len(item) > 250
                    for item in candidates
                )
            ):

                return self.error(
                    "Invalid application candidates"
                )

        return dict(result)

    def handle_result(self, message):

        if not isinstance(message, dict):
            return False

        if message.get("type") != "device_result":
            return False

        request_id = message.get("request_id")

        if not isinstance(request_id, str):
            return False

        pending = self.pending_actions.get(
            request_id
        )

        if pending is None:
            return False

        future = pending["future"]

        if future.done():
            return False

        action = pending["action"]

        result = self.validate_response(
            action,
            message.get("result")
        )

        future.set_result(result)

        return True

    def close(self):

        for pending in self.pending_actions.values():

            future = pending["future"]

            if not future.done():
                future.cancel()

        self.pending_actions.clear()


if __name__ == "__main__":

    print("SANA Device Bridge Initialized")
    print("Active Action Authorization: Enabled")
    print("Response Schema Validation: Enabled")
    print("Full Response Logging: Disabled")
    print("Request Timeout: 10 seconds")
    print("DEVICE BRIDGE READY")